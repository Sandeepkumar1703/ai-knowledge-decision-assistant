package com.example.assistant.service.pipeline;

import com.example.assistant.domain.UsageEvent;
import com.example.assistant.repository.UsageEventRepository;
import com.example.assistant.service.classifier.QuestionClassifier;
import com.example.assistant.service.decision.*;
import com.example.assistant.service.llm.LlmClient;
import com.example.assistant.service.policy.PolicyRule;
import com.example.assistant.service.policy.PolicyRuleExtractor;
import com.example.assistant.service.retrieval.RetrievalService;
import com.example.assistant.service.retrieval.RetrievedChunk;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class AskPipeline {
    private static final int DECISION_POOL_SIZE = 4;
    private static final String HUMAN_REVIEW_MESSAGE =
            "I couldn't complete the policy checks safely. Please contact a human reviewer.";
    private static final Pattern PROCEDURE_QUESTION = Pattern.compile(
            "(?i)\\b(?:how\\s+(?:do|can|to|should|would)|steps?\\s+(?:to|for)|"
                    + "process\\s+(?:to|for)|procedure\\s+(?:to|for))\\b");
    private static final Pattern YEAR_QUESTION = Pattern.compile(
            "(?i)\\b(?:first|second|third|fourth|fifth|sixth|[0-9]+(?:st|nd|rd|th)?)\\s*-?\\s*year\\b");
    private static final Pattern YEAR_THRESHOLD_SENTENCE = Pattern.compile(
            "(?i)\\b(?:first|second|third|fourth|fifth|sixth|[1-6](?:st|nd|rd|th)?)\\s*-?\\s*year"
                    + "\\s+(?:or\\s+)?above\\b|\\byear(?:\\s+of\\s+study)?\\s+[0-9]+\\s*(?:to|-|through)\\s*[0-9]+\\b"
                    + "|\\b(?:year|years)\\b.{0,30}\\b(?:above|or more|at least|minimum|to|through)\\b");
    private static final Pattern NUMBERED_STEP = Pattern.compile("^\\s*(\\d+)[.)]\\s+\\S.*");

    private final RetrievalService retrieval;
    private final QuestionClassifier classifier;
    private final BooleanDecision booleanDecision;
    private final ScoreDecision scoreDecision;
    private final ChoiceDecision choiceDecision;
    private final DecompositionService decompositionService;
    private final PolicyRuleExtractor ruleExtractor;
    private final LlmClient llm;
    private final UsageEventRepository usage;
    private final double threshold;
    private final long decisionTimeoutMs;
    private final ExecutorService decisionExecutor = Executors.newFixedThreadPool(DECISION_POOL_SIZE,
            Thread.ofPlatform().daemon().name("policy-decision-", 0).factory());

    public AskPipeline(RetrievalService retrieval, QuestionClassifier classifier,
                       BooleanDecision booleanDecision, ScoreDecision scoreDecision,
                       ChoiceDecision choiceDecision, DecompositionService decompositionService,
                       PolicyRuleExtractor ruleExtractor, LlmClient llm, UsageEventRepository usage,
                       @Value("${app.retrieval.confidence-threshold:0.75}") double threshold,
                       @Value("${app.decisions.timeout-ms:3000}") long decisionTimeoutMs) {
        this.retrieval = retrieval;
        this.classifier = classifier;
        this.booleanDecision = booleanDecision;
        this.scoreDecision = scoreDecision;
        this.choiceDecision = choiceDecision;
        this.decompositionService = decompositionService;
        this.ruleExtractor = ruleExtractor;
        this.llm = llm;
        this.usage = usage;
        this.threshold = threshold;
        this.decisionTimeoutMs = Math.max(1, decisionTimeoutMs);
    }

    public AskResponse ask(Long orgId, String question) {
        if (orgId == null) throw new IllegalArgumentException("Assistant tenant is required");
        if (question == null || question.isBlank()) throw new IllegalArgumentException("Question cannot be empty");
        if (question.length() > 2000) throw new IllegalArgumentException("Question is limited to 2000 characters");

        usage.save(new UsageEvent(orgId, "asked", question));
        List<RetrievedChunk> chunks = retrieval.retrieve(orgId, question, 5);
        QuestionClassifier.QuestionType questionType = classifier.classify(question);
        if (chunks.isEmpty() || chunks.get(0).score() < threshold) {
            usage.save(new UsageEvent(orgId, "unable_to_answer", question));
            return unableAnswer(questionType.name().toLowerCase(Locale.ROOT));
        }

        if (questionType == QuestionClassifier.QuestionType.MULTI_CONDITION_DECISION
                || questionType == QuestionClassifier.QuestionType.COMPARISON) {
            chunks = retrieval.includeMatchedDocumentChunks(orgId, chunks);
            return decisionPath(orgId, question, questionType, chunks);
        }

        return groundedAnswer(orgId, question, questionType, chunks);
    }

    @PreDestroy
    public void shutdownDecisionExecutor() {
        decisionExecutor.shutdown();
    }

    private AskResponse groundedAnswer(Long orgId, String question, QuestionClassifier.QuestionType questionType,
                                       List<RetrievedChunk> chunks) {
        String context = context(chunks);
        String answer = generate(
                "Answer only from the provided context; if missing, say so. Cite claims as [filename - Page N].",
                context, question);
        answer = citationVerifier(answer, chunks);
        usage.save(new UsageEvent(orgId, "answered", question));
        boolean extractive = answer.startsWith("EXTRACTIVE MODE:");
        RetrievedChunk extractiveChunk = extractive ? mostRelevant(chunks, 1).get(0) : null;
        if (extractive) answer = extractiveAnswer(question, extractiveChunk);
        List<RetrievedChunk> referenceCandidates = extractive ? List.of(extractiveChunk) : chunks;
        return new AskResponse(answer, references(referenceCandidates, answer), questionType.name().toLowerCase(Locale.ROOT),
                List.of(), null, true, extractive ? "extractive" : "llm",
                extractive ? "The answer is an extractive fallback because the LLM is unavailable." : null,
                null, List.of(), extractive);
    }

    private AskResponse decisionPath(Long orgId, String question, QuestionClassifier.QuestionType type,
                                     List<RetrievedChunk> chunks) {
        List<PolicyRule> rules = List.of();
        Decomposition decomposition = null;
        List<CompletableFuture<DecisionResult<Boolean>>> ruleFutures = new ArrayList<>();
        CompletableFuture<DecisionResult<Double>> scoreFuture = null;
        try {
            rules = Objects.requireNonNull(ruleExtractor.extractRules(question, chunks));
            if (type == QuestionClassifier.QuestionType.COMPARISON && rules.isEmpty()) {
                return groundedAnswer(orgId, question, type, chunks);
            }

            Decomposition extracted = Objects.requireNonNull(
                    decompositionService.decompose(question, type, chunks, rules));
            List<String> selectedDocuments = choiceDecision.selectPolicyDocuments(rules, chunks);
            List<PolicyRule> applicableRules = rules.stream()
                    .filter(rule -> selectedDocuments.contains(rule.sourceDoc()))
                    .toList();
            if (type == QuestionClassifier.QuestionType.COMPARISON
                    && applicableRules.stream().noneMatch(rule -> findFact(extracted.facts(), rule.field()) != null)) {
                return groundedAnswer(orgId, question, type, chunks);
            }

            DecisionResult<String> choice = choiceDecision.selectPolicy(question, applicableRules, chunks);
            List<RetrievedChunk> policyChunks = chunks.stream()
                    .filter(chunk -> selectedDocuments.contains(chunk.filename()))
                    .toList();
            decomposition = decompositionService.withRuleRequirements(extracted, applicableRules);
            Decomposition resolvedDecomposition = decomposition;

            for (PolicyRule rule : applicableRules) {
                ruleFutures.add(CompletableFuture.supplyAsync(() ->
                        booleanDecision.evaluate(rule, findFact(resolvedDecomposition.facts(), rule.field())),
                        decisionExecutor));
            }
            scoreFuture = CompletableFuture.supplyAsync(
                    () -> scoreDecision.scorePolicySupport(policyChunks, applicableRules), decisionExecutor);

            List<CompletableFuture<?>> futures = new ArrayList<>(ruleFutures);
            futures.add(scoreFuture);
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                    .orTimeout(decisionTimeoutMs, TimeUnit.MILLISECONDS).join();
            return combine(orgId, question, type, chunks, policyChunks, selectedDocuments,
                    applicableRules, decomposition, choice,
                    ruleFutures.stream().map(CompletableFuture::join).toList(), scoreFuture.join());
        } catch (RuntimeException ex) {
            ruleFutures.forEach(future -> future.cancel(true));
            if (scoreFuture != null) scoreFuture.cancel(true);
            return decisionFailure(orgId, question, type, chunks, decomposition, rules);
        }
    }

    private AskResponse combine(Long orgId, String question, QuestionClassifier.QuestionType type,
                                List<RetrievedChunk> chunks, List<RetrievedChunk> policyChunks,
                                List<String> selectedDocuments,
                                List<PolicyRule> applicableRules, Decomposition decomposition,
                                DecisionResult<String> choice, List<DecisionResult<Boolean>> ruleResults,
                                DecisionResult<Double> score) {
        boolean failedRule = false;
        boolean missingFact = !decomposition.missingFacts().isEmpty();
        List<AskResponse.DecisionView> decisions = new ArrayList<>();

        for (int i = 0; i < applicableRules.size(); i++) {
            PolicyRule rule = applicableRules.get(i);
            DecisionResult<Boolean> result = ruleResults.get(i);
            boolean value = Boolean.TRUE.equals(result.value());
            if (result.value() == null) {
                missingFact = true;
            } else if (rule.kind() == PolicyRule.Kind.REQUIREMENT && !value
                    || rule.kind() == PolicyRule.Kind.EXCLUSION && value) {
                failedRule = true;
            }
            decisions.add(new AskResponse.DecisionView(
                    "boolean:" + rule.field(),
                    result.value(), result.confidence(), result.evidence(), rule.sourceDoc(), rule.page(),
                    ruleLabel(rule)));
        }

        decisions.add(new AskResponse.DecisionView("choice", choice.value(),
                choice.confidence(), choice.evidence(), choice.value(), sourcePage(chunks, choice.value()),
                "Choose the top policy and include " + selectedDocuments.size()
                        + " document(s) within " + ChoiceDecision.POLICY_SCORE_MARGIN
                        + " of its retrieval score."));
        RetrievedChunk scoreSource = policyChunks.isEmpty() ? null : policyChunks.get(0);
        decisions.add(new AskResponse.DecisionView("score", score.value(), score.confidence(),
                score.evidence(), scoreSource == null ? null : scoreSource.filename(),
                scoreSource == null ? null : scoreSource.page(),
                "Fraction of selected-document policy rules directly supported by retrieved text."));

        boolean lowSupport = score.value() == null || score.value() < threshold;
        String verdict;
        if (failedRule) verdict = "NOT_ELIGIBLE";
        else if (missingFact || lowSupport || applicableRules.isEmpty() || choice.value() == null) verdict = "NEEDS_REVIEW";
        else verdict = "ELIGIBLE";

        String structured = "Verdict: " + verdict + ". Selected policy: " + choice.value()
                + ". Rules: " + applicableRules + ". Decisions: " + decisions;
        String answer = generate(
                "Write a grounded natural-language answer from ONLY this structured result and retrieved context. "
                        + "Do not change the verdict or invent facts.",
                context(policyChunks) + "\n" + structured, question);
        boolean extractive = answer.startsWith("EXTRACTIVE MODE:");
        boolean contradicted = !extractive && contradictsVerdict(answer, verdict);
        boolean missingFactsNeedAnswer = verdict.equals("NEEDS_REVIEW") && !decomposition.missingFacts().isEmpty();
        if (extractive || contradicted || missingFactsNeedAnswer) {
            answer = decisionFallbackAnswer(verdict, applicableRules, decisions, decomposition.missingFacts());
        }
        answer = citationVerifier(answer, chunks);
        boolean answered = !verdict.equals("NEEDS_REVIEW");
        usage.save(new UsageEvent(orgId, answered ? "answered" : "needs_human_review", question));
        return new AskResponse(answer, references(chunks, answer, selectedDocuments), type.name().toLowerCase(Locale.ROOT), decisions,
                verdict, answered, extractive ? "extractive" : contradicted || missingFactsNeedAnswer ? "system1" : "llm",
                extractive ? "The answer is an extractive fallback because the LLM is unavailable."
                        : contradicted ? "The generated answer contradicted the deterministic verdict; showing the verified decision result."
                        : missingFactsNeedAnswer ? "The answer names facts needed to complete the policy checks."
                        : null,
                decomposition, applicableRules, extractive);
    }

    private String ruleLabel(PolicyRule rule) {
        String expression = rule.field() + " " + rule.operator() + " " + rule.value();
        if (rule.kind() == PolicyRule.Kind.EXCLUSION) {
            return "EXCLUSION: " + expression + " triggers NOT_ELIGIBLE when true.";
        }
        return "REQUIREMENT: " + expression + " must pass; failure triggers NOT_ELIGIBLE.";
    }

    private String decisionFallbackAnswer(String verdict, List<PolicyRule> rules,
                                          List<AskResponse.DecisionView> decisions, List<String> missingFacts) {
        if ("NEEDS_REVIEW".equals(verdict) && !missingFacts.isEmpty()) {
            List<String> names = missingFacts.stream().map(this::missingFactName).distinct().toList();
            String missing = names.size() == 1 ? names.get(0)
                    : String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.get(names.size() - 1);
            return "I could not find your " + missing + ". Please include "
                    + (names.size() == 1 ? "it." : "them.");
        }
        String explanation = "Some required facts or policy checks could not be completed safely.";
        if ("ELIGIBLE".equals(verdict)) {
            explanation = "The provided facts satisfy the applicable extracted policy rules.";
        } else if ("NOT_ELIGIBLE".equals(verdict)) {
            for (PolicyRule rule : rules) {
                AskResponse.DecisionView result = decisions.stream()
                        .filter(decision -> decision.type().equals("boolean:" + rule.field()))
                        .findFirst().orElse(null);
                if (result == null || !(result.value() instanceof Boolean value)) continue;
                if (rule.kind() == PolicyRule.Kind.EXCLUSION && value) {
                    explanation = "The policy exclusion for " + rule.field().replace('_', ' ') + " was triggered.";
                    break;
                }
                if (rule.kind() == PolicyRule.Kind.REQUIREMENT && !value) {
                    explanation = "The required policy condition for " + rule.field().replace('_', ' ')
                            + " was not met.";
                    break;
                }
            }
        }
        String sources = rules.stream()
                .map(rule -> "[" + rule.sourceDoc() + " - Page " + rule.page() + "]")
                .distinct()
                .collect(java.util.stream.Collectors.joining(", "));
        return explanation + " Decision: " + verdict + "."
                + (sources.isBlank() ? "" : " Sources: " + sources + ".");
    }

    private boolean contradictsVerdict(String answer, String verdict) {
        String negativeClaim = "\\b(?:not\\s+(?:eligible|qualified|approved)|ineligible|unqualified|disqualified)\\b";
        String positiveClaim = "\\b(?:eligible|qualified|approved)\\b";
        if ("NOT_ELIGIBLE".equals(verdict)) {
            String withoutNegativeClaims = answer.toLowerCase(Locale.ROOT).replaceAll(negativeClaim, "");
            return withoutNegativeClaims.matches("(?s).*" + positiveClaim + ".*");
        }
        if ("ELIGIBLE".equals(verdict)) {
            String lower = answer.toLowerCase(Locale.ROOT);
            String withoutNegatedNegative = lower.replaceAll("\\bnot\\s+(?:ineligible|unqualified|disqualified)\\b", "");
            return withoutNegatedNegative.matches("(?s).*" + negativeClaim + ".*");
        }
        return false;
    }

    private AskResponse decisionFailure(Long orgId, String question, QuestionClassifier.QuestionType type,
                                        List<RetrievedChunk> chunks, Decomposition decomposition,
                                        List<PolicyRule> rules) {
        usage.save(new UsageEvent(orgId, "needs_human_review", question));
        return new AskResponse(HUMAN_REVIEW_MESSAGE, references(chunks, HUMAN_REVIEW_MESSAGE), type.name().toLowerCase(Locale.ROOT),
                List.of(new AskResponse.DecisionView("decision_failure", null, 0.0,
                        "A policy decision failed or exceeded its time limit.", null, null,
                        "Policy evaluation failed or timed out; human review is required.")),
                "NEEDS_REVIEW", false, "system1", HUMAN_REVIEW_MESSAGE, decomposition, rules, false);
    }

    private AskResponse unableAnswer(String type) {
        return new AskResponse("The knowledge base does not contain information to answer this.", List.of(), type,
                List.of(), null, false, "extractive", null, null, List.of(), false);
    }

    private String generate(String systemPrompt, String context, String question) {
        try {
            String answer = llm.generate(systemPrompt, context, question);
            return answer == null || answer.isBlank() ? "EXTRACTIVE MODE: " + context : answer;
        } catch (RuntimeException ex) {
            return "EXTRACTIVE MODE: " + context;
        }
    }

    private Decomposition.Fact findFact(List<Decomposition.Fact> facts, String field) {
        String expected = normalize(field);
        return facts.stream().filter(fact -> normalize(fact.name()).equals(expected)
                        || expected.equals("gpa") && normalize(fact.name()).equals("grade_point_average"))
                .findFirst().orElse(null);
    }

    private int sourcePage(List<RetrievedChunk> chunks, String document) {
        return chunks.stream().filter(chunk -> chunk.filename().equals(document))
                .mapToInt(RetrievedChunk::page).findFirst().orElse(0);
    }

    private String normalize(String value) {
        String normalized = value.toLowerCase(Locale.ROOT).replace('_', ' ').replace("grade point average", "gpa");
        return normalized.replaceAll("[^a-z0-9]+", "_").replaceAll("^_|_$", "");
    }

    private String context(List<RetrievedChunk> chunks) {
        StringBuilder context = new StringBuilder();
        for (RetrievedChunk chunk : chunks) {
            context.append("[").append(chunk.filename()).append(" — Page ").append(chunk.page()).append("] ")
                    .append(chunk.text()).append('\n');
        }
        return context.toString();
    }

    private List<RetrievedChunk> mostRelevant(List<RetrievedChunk> chunks, int limit) {
        return chunks.stream().sorted(Comparator.comparingDouble(RetrievedChunk::score).reversed())
                .limit(limit).toList();
    }

    private String extractiveAnswer(String question, RetrievedChunk topChunk) {
        List<String> sentences = splitSentences(topChunk.text());
        Set<String> questionTerms = meaningfulTerms(question);
        List<RankedSentence> ranked = new ArrayList<>();
        for (int i = 0; i < sentences.size(); i++) {
            String sentence = sentences.get(i).trim();
            if (!sentence.isBlank()) {
                ranked.add(new RankedSentence(i, sentence, overlap(questionTerms, meaningfulTerms(sentence))));
            }
        }
        List<RankedSentence> selected;
        if (PROCEDURE_QUESTION.matcher(question).find()) {
            selected = longestNumberedSequence(ranked);
            if (selected.isEmpty()) {
                selected = ranked.stream().filter(sentence -> sentence.overlap() > 0).toList();
            }
        } else {
            boolean asksAboutYear = YEAR_QUESTION.matcher(question).find();
            selected = ranked.stream()
                    .sorted(Comparator.comparingInt((RankedSentence sentence) ->
                                    asksAboutYear && YEAR_THRESHOLD_SENTENCE.matcher(sentence.text()).find() ? 1 : 0)
                            .reversed()
                            .thenComparing(Comparator.comparingInt(RankedSentence::overlap).reversed())
                            .thenComparingInt(RankedSentence::position))
                    .limit(2)
                    .sorted(Comparator.comparingInt(RankedSentence::position))
                    .toList();
        }
        return selected.stream()
                .map(sentence -> sentence.text() + " [" + topChunk.filename() + " - Page " + topChunk.page() + "]")
                .collect(java.util.stream.Collectors.joining(" "));
    }

    private List<String> splitSentences(String text) {
        String[] parts = text.split("(?<=[.!?])\\s+");
        List<String> sentences = new ArrayList<>();
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i].trim();
            if (part.matches("\\d+[.)]") && i + 1 < parts.length) {
                sentences.add(part + " " + parts[++i].trim());
            } else if (!part.isBlank()) {
                sentences.add(part);
            }
        }
        return sentences;
    }

    private List<RankedSentence> longestNumberedSequence(List<RankedSentence> sentences) {
        List<List<RankedSentence>> sequences = new ArrayList<>();
        List<RankedSentence> current = new ArrayList<>();
        int previousNumber = -1;
        for (RankedSentence sentence : sentences) {
            Matcher step = NUMBERED_STEP.matcher(sentence.text());
            if (!step.matches()) {
                if (!current.isEmpty()) sequences.add(List.copyOf(current));
                current.clear();
                previousNumber = -1;
                continue;
            }
            int number = Integer.parseInt(step.group(1));
            if (!current.isEmpty() && number != previousNumber + 1) {
                sequences.add(List.copyOf(current));
                current.clear();
            }
            current.add(sentence);
            previousNumber = number;
        }
        if (!current.isEmpty()) sequences.add(List.copyOf(current));
        return sequences.stream()
                .max(Comparator.<List<RankedSentence>>comparingInt(List::size)
                        .thenComparingInt(sequence -> sequence.stream()
                                .mapToInt(RankedSentence::overlap).sum()))
                .orElse(List.of());
    }

    private Set<String> meaningfulTerms(String text) {
        Set<String> terms = new HashSet<>();
        Matcher matcher = Pattern.compile("[\\p{L}\\p{N}]{3,}").matcher(text.toLowerCase(Locale.ROOT));
        while (matcher.find()) terms.add(matcher.group());
        return terms;
    }

    private int overlap(Set<String> left, Set<String> right) {
        int count = 0;
        for (String term : left) if (right.contains(term)) count++;
        return count;
    }

    private record RankedSentence(int position, String text, int overlap) {}

    private List<AskResponse.Reference> references(List<RetrievedChunk> chunks, String answer) {
        return references(chunks, answer, List.of());
    }

    private List<AskResponse.Reference> references(List<RetrievedChunk> chunks, String answer,
                                                  List<String> selectedDocuments) {
        Pattern citation = Pattern.compile("\\[([^\\]]+?)\\s*[-\\u2013\\u2014]\\s*Page\\s+(\\d+)\\]");
        Matcher matcher = citation.matcher(answer);
        LinkedHashMap<String, RetrievedChunk> cited = new LinkedHashMap<>();
        while (matcher.find()) {
            String filename = matcher.group(1).trim();
            int page = Integer.parseInt(matcher.group(2));
            chunks.stream().filter(chunk -> chunk.filename().equals(filename) && chunk.page() == page)
                    .findFirst().ifPresent(chunk -> cited.putIfAbsent(filename + ":" + page, chunk));
        }
        if (!cited.isEmpty()) return cited.values().stream().map(this::reference).toList();

        List<RetrievedChunk> selected = selectedDocuments.stream()
                .map(document -> chunks.stream().filter(chunk -> chunk.filename().equals(document))
                        .max(Comparator.comparingDouble(RetrievedChunk::score)).orElse(null))
                .filter(Objects::nonNull).toList();
        if (!selected.isEmpty()) return selected.stream().map(this::reference).toList();

        return mostRelevant(chunks, 1).stream().map(this::reference).toList();
    }

    private AskResponse.Reference reference(RetrievedChunk chunk) {
        return new AskResponse.Reference(chunk.filename(), chunk.page(),
                chunk.text().length() > 280 ? chunk.text().substring(0, 280) : chunk.text());
    }

    private String missingFactName(String field) {
        return switch (normalize(field)) {
            case "gpa" -> "GPA";
            case "year" -> "year of study";
            case "sports_scholarship" -> "sports scholarship status";
            default -> field.replace('_', ' ').trim();
        };
    }

    private String citationVerifier(String answer, List<RetrievedChunk> chunks) {
        java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(
                "\\[([^\\]]+?)\\s*[-\\u2013\\u2014]\\s*Page\\s+(\\d+)\\]");
        java.util.regex.Matcher matcher = pattern.matcher(answer);
        Set<String> allowed = new HashSet<>();
        for (RetrievedChunk chunk : chunks) allowed.add(chunk.filename() + "-" + chunk.page());
        StringBuffer output = new StringBuffer();
        while (matcher.find()) {
            String key = matcher.group(1).trim() + "-" + matcher.group(2);
            matcher.appendReplacement(output, allowed.contains(key) ? java.util.regex.Matcher.quoteReplacement(matcher.group()) : "");
        }
        matcher.appendTail(output);
        return output.toString();
    }
}
