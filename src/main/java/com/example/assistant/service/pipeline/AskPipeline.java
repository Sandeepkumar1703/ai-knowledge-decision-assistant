package com.example.assistant.service.pipeline;

import com.example.assistant.domain.UsageEvent;
import com.example.assistant.repository.UsageEventRepository;
import com.example.assistant.service.classifier.QuestionClassifier;
import com.example.assistant.service.decision.*;
import com.example.assistant.service.llm.LlmClient;
import com.example.assistant.service.retrieval.RetrievalService;
import com.example.assistant.service.retrieval.RetrievedChunk;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class AskPipeline {
    private final RetrievalService retrieval;
    private final QuestionClassifier classifier;
    private final BooleanDecision booleanDecision;
    private final ScoreDecision scoreDecision;
    private final ChoiceDecision choiceDecision;
    private final LlmClient llm;
    private final UsageEventRepository usage;
    private final double threshold;

    public AskPipeline(RetrievalService retrieval, QuestionClassifier classifier,
                       BooleanDecision booleanDecision, ScoreDecision scoreDecision,
                       ChoiceDecision choiceDecision, LlmClient llm, UsageEventRepository usage,
                       @Value("${app.retrieval.confidence-threshold:0.35}") double threshold) {
        this.retrieval = retrieval; this.classifier = classifier; this.booleanDecision = booleanDecision;
        this.scoreDecision = scoreDecision; this.choiceDecision = choiceDecision; this.llm = llm;
        this.usage = usage; this.threshold = threshold;
    }

    public AskResponse ask(Long orgId, String question) {
        if (orgId == null) throw new IllegalArgumentException("Assistant tenant is required");
        if (question == null || question.isBlank()) throw new IllegalArgumentException("Question cannot be empty");
        if (question.length() > 2000) throw new IllegalArgumentException("Question is limited to 2000 characters");

        long start = System.currentTimeMillis();
        usage.save(new UsageEvent(orgId, "asked", question));
        List<RetrievedChunk> chunks = retrieval.retrieve(orgId, question, 5);
        if (chunks.isEmpty() || chunks.get(0).score() < threshold) {
            usage.save(new UsageEvent(orgId, "unable_to_answer", question));
            return unableAnswer(classifier.classify(question).name().toLowerCase());
        }

        var questionType = classifier.classify(question);
        if (questionType == QuestionClassifier.QuestionType.MULTI_CONDITION_DECISION
                || questionType == QuestionClassifier.QuestionType.COMPARISON) {
            return decisionPath(orgId, question, questionType, chunks, start);
        }

        String context = context(chunks);
        String answer = llm.generate("Answer only from the provided context; if missing, say so. Cite claims as [filename - Page N].",
                context, question);
        answer = citationVerifier(answer, chunks);
        usage.save(new UsageEvent(orgId, "answered", question));
        boolean extractive = answer.startsWith("EXTRACTIVE MODE:");
        return new AskResponse(answer, references(chunks), questionType.name().toLowerCase(), List.of(), null,
                true, extractive ? "extractive" : "llm", extractive ? "Running without an LLM in extractive mode." : null);
    }

    private AskResponse decisionPath(Long orgId, String question,
                                     QuestionClassifier.QuestionType type,
                                     List<RetrievedChunk> chunks, long start) {
        Double gpa = extractNumber(question, "(?:gpa|grade point average)\\s*(?:is)?\\s*([0-9]+(?:\\.[0-9]+)?)");
        Double year = extractNumber(question, "([1-4])(?:st|nd|rd|th)?\\s+year");

        CompletableFuture<DecisionResult<Boolean>> gpaDecision = CompletableFuture.supplyAsync(() ->
                booleanDecision.decide(new DecisionInput(question, chunks, "gpa-minimum", ">=", 8.0, gpa)));
        CompletableFuture<DecisionResult<Boolean>> yearDecision = CompletableFuture.supplyAsync(() ->
                booleanDecision.decide(new DecisionInput(question, chunks, "year-limit", "<=", 4.0, year)));
        CompletableFuture<DecisionResult<Double>> scoreDecisionFuture = CompletableFuture.supplyAsync(() ->
                scoreDecision.decide(new DecisionInput(question, chunks, "policy-support", null, null, null)));
        CompletableFuture<DecisionResult<String>> choiceDecisionFuture = CompletableFuture.supplyAsync(() ->
                choiceDecision.decide(new DecisionInput(question, chunks, "category", null, null, null)));

        CompletableFuture.allOf(gpaDecision, yearDecision, scoreDecisionFuture, choiceDecisionFuture).join();
        var gpaResult = gpaDecision.join(); var yearResult = yearDecision.join();
        var scoreResult = scoreDecisionFuture.join(); var choiceResult = choiceDecisionFuture.join();

        boolean missing = gpaResult.confidence() == 0.0 || yearResult.confidence() == 0.0;
        boolean eligible = !missing && Boolean.TRUE.equals(gpaResult.value()) && Boolean.TRUE.equals(yearResult.value())
                && scoreResult.value() >= threshold;
        String verdict = missing ? "NEEDS_REVIEW" : (eligible ? "ELIGIBLE" : "NOT_ELIGIBLE");

        List<AskResponse.DecisionView> decisions = List.of(
                new AskResponse.DecisionView("boolean:gpa", gpaResult.value(), gpaResult.confidence(), gpaResult.evidence()),
                new AskResponse.DecisionView("boolean:year", yearResult.value(), yearResult.confidence(), yearResult.evidence()),
                new AskResponse.DecisionView("score", scoreResult.value(), scoreResult.confidence(), scoreResult.evidence()),
                new AskResponse.DecisionView("choice", choiceResult.value(), choiceResult.confidence(), choiceResult.evidence()));

        String structured = "Verdict: " + verdict + ". Decisions: " + decisions;
        String answer = llm.generate("Write a grounded natural-language answer from ONLY this structured result and context. Do not decide eligibility yourself.",
                context(chunks) + "\n" + structured, question);
        answer = citationVerifier(answer, chunks);
        usage.save(new UsageEvent(orgId, missing ? "needs_human_review" : "answered", question));
        boolean extractive = answer.startsWith("EXTRACTIVE MODE:");
        return new AskResponse(answer, references(chunks), type.name().toLowerCase(), decisions, verdict,
                !missing, extractive ? "extractive" : "llm",
                extractive ? "Running without an LLM in extractive mode." : null);
    }

    private AskResponse unableAnswer(String type) {
        return new AskResponse("The knowledge base does not contain information to answer this.", List.of(), type,
                List.of(), null, false, "extractive", null);
    }

    private Double extractNumber(String text, String regex) {
        Matcher matcher = Pattern.compile(regex, Pattern.CASE_INSENSITIVE).matcher(text);
        return matcher.find() ? Double.valueOf(matcher.group(1)) : null;
    }

    private String context(List<RetrievedChunk> chunks) {
        StringBuilder context = new StringBuilder();
        for (RetrievedChunk chunk : chunks) context.append("[").append(chunk.filename()).append(" - Page ").append(chunk.page()).append("] ").append(chunk.text()).append("\n");
        return context.toString();
    }

    private List<AskResponse.Reference> references(List<RetrievedChunk> chunks) {
        return chunks.stream().map(chunk -> new AskResponse.Reference(chunk.filename(), chunk.page(),
                        chunk.text().length() > 280 ? chunk.text().substring(0, 280) : chunk.text()))
                .distinct().limit(5).toList();
    }

    private String citationVerifier(String answer, List<RetrievedChunk> chunks) {
        Pattern pattern = Pattern.compile("\\[([^\\]]+?)\\s+-\\s+Page\\s+(\\d+)\\]");
        Matcher matcher = pattern.matcher(answer);
        Set<String> allowed = new HashSet<>();
        for (RetrievedChunk chunk : chunks) allowed.add(chunk.filename() + "-" + chunk.page());
        StringBuffer output = new StringBuffer();
        while (matcher.find()) {
            String key = matcher.group(1).trim() + "-" + matcher.group(2);
            matcher.appendReplacement(output, allowed.contains(key) ? Matcher.quoteReplacement(matcher.group()) : "");
        }
        matcher.appendTail(output);
        return output.toString();
    }
}
