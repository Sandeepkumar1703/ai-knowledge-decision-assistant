package com.example.assistant;

import com.example.assistant.repository.UsageEventRepository;
import com.example.assistant.service.classifier.QuestionClassifier;
import com.example.assistant.service.decision.*;
import com.example.assistant.service.llm.LlmClient;
import com.example.assistant.service.pipeline.AskPipeline;
import com.example.assistant.service.pipeline.AskResponse;
import com.example.assistant.service.policy.PolicyRule;
import com.example.assistant.service.policy.PolicyRuleExtractor;
import com.example.assistant.service.retrieval.RetrievalService;
import com.example.assistant.service.retrieval.RetrievedChunk;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AskPipelineHardeningTests {
    private static final String COMPARISON = "Compare the scholarship requirements.";
    private static final String DECISION =
            "I'm a 2nd year student with GPA 8.2 and a sports scholarship, am I eligible?";
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void comparisonWithoutRulesUsesGroundedAnswerPath() {
        RetrievedChunk source = chunk("Scholarship_Rules.pdf", 1, 1.0,
                "Merit scholarship renewal and initial requirements.");
        PolicyRuleExtractor extractor = mock(PolicyRuleExtractor.class);
        when(extractor.extractRules(anyString(), anyList())).thenReturn(List.of());
        DecompositionService decomposition = mock(DecompositionService.class);
        LlmClient llm = answerLlm("The document compares renewal and initial requirements.");

        AskResponse response = pipeline(List.of(source), llm, extractor, decomposition,
                new BooleanDecision(), new ScoreDecision(), mock(UsageEventRepository.class)).ask(1L, COMPARISON);

        assertNull(response.verdict());
        assertTrue(response.decisions().isEmpty());
        assertTrue(response.answer().contains("compares"));
        verifyNoInteractions(decomposition);
    }

    @Test
    void comparisonWithoutAnyMatchingFactUsesGroundedAnswerPath() {
        RetrievedChunk source = chunk("Scholarship_Rules.pdf", 1, 1.0,
                "Merit scholarship requires GPA of at least 8.0.");
        PolicyRuleExtractor extractor = mock(PolicyRuleExtractor.class);
        when(extractor.extractRules(anyString(), anyList())).thenReturn(List.of(
                rule("gpa", ">=", 8.0, PolicyRule.Kind.REQUIREMENT, "Scholarship_Rules.pdf", 1)));
        DecompositionService decomposition = mock(DecompositionService.class);
        when(decomposition.decompose(anyString(), any(), anyList(), anyList()))
                .thenReturn(decomposition(List.of(), List.of()));
        LlmClient llm = answerLlm("The retrieved policy compares its scholarship requirements.");

        AskResponse response = pipeline(List.of(source), llm, extractor, decomposition,
                new BooleanDecision(), new ScoreDecision(), mock(UsageEventRepository.class)).ask(1L, COMPARISON);

        assertNull(response.verdict());
        assertTrue(response.decisions().isEmpty());
        assertTrue(response.answer().contains("compares"));
    }

    @Test
    void comparisonWithApplicableRuleAndMatchingFactUsesDecisionPath() {
        RetrievedChunk source = chunk("Scholarship_Rules.pdf", 1, 1.0,
                "Merit scholarship requires GPA of at least 8.0.");
        PolicyRuleExtractor extractor = mock(PolicyRuleExtractor.class);
        when(extractor.extractRules(anyString(), anyList())).thenReturn(List.of(
                rule("gpa", ">=", 8.0, PolicyRule.Kind.REQUIREMENT, source.filename(), 1)));
        DecompositionService decomposition = decompositionFor(fact("gpa", 8.5, "NUMBER"));

        AskResponse response = pipeline(List.of(source), unavailableLlm(), extractor, decomposition,
                new BooleanDecision(), new ScoreDecision(), mock(UsageEventRepository.class))
                .ask(1L, "Compare the GPA requirement for an applicant with GPA 8.5.");

        assertEquals("ELIGIBLE", response.verdict());
        assertTrue(response.decisions().stream().anyMatch(decision -> decision.type().equals("boolean:gpa")));
    }

    @Test
    void ruleExtractionFailureReturnsNeedsReview() {
        PolicyRuleExtractor extractor = mock(PolicyRuleExtractor.class);
        when(extractor.extractRules(anyString(), anyList())).thenThrow(new IllegalStateException("extract failed"));

        AskResponse response = pipeline(List.of(scholarshipChunk()), unavailableLlm(), extractor,
                mock(DecompositionService.class), new BooleanDecision(), new ScoreDecision(),
                mock(UsageEventRepository.class)).ask(1L, DECISION);

        assertEquals("NEEDS_REVIEW", response.verdict());
        assertTrue(response.answer().contains("human reviewer"));
    }

    @Test
    void decompositionFailureReturnsNeedsReview() {
        PolicyRuleExtractor extractor = mock(PolicyRuleExtractor.class);
        when(extractor.extractRules(anyString(), anyList())).thenReturn(scholarshipRules());
        DecompositionService decomposition = mock(DecompositionService.class);
        when(decomposition.decompose(anyString(), any(), anyList(), anyList()))
                .thenThrow(new IllegalStateException("decomposition failed"));

        AskResponse response = pipeline(List.of(scholarshipChunk()), unavailableLlm(), extractor,
                decomposition, new BooleanDecision(), new ScoreDecision(),
                mock(UsageEventRepository.class)).ask(1L, DECISION);

        assertEquals("NEEDS_REVIEW", response.verdict());
        assertTrue(response.answer().contains("human reviewer"));
    }

    @Test
    void citationVerifierKeepsAllDashFormsAndRemovesUnknownReferences() {
        List<RetrievedChunk> sources = List.of(
                chunk("Scholarship_Rules.pdf", 1, 1.0, "First page."),
                chunk("Scholarship_Rules.pdf", 2, 0.9, "Second page."));
        LlmClient llm = answerLlm("Valid [Scholarship_Rules.pdf - Page 1], "
                + "[Scholarship_Rules.pdf – Page 2], and [Scholarship_Rules.pdf — Page 1]. "
                + "Invalid [Other.pdf — Page 9].");
        PolicyRuleExtractor extractor = mock(PolicyRuleExtractor.class);
        AskResponse response = pipeline(sources, llm, extractor, mock(DecompositionService.class),
                new BooleanDecision(), new ScoreDecision(), mock(UsageEventRepository.class))
                .ask(1L, "What information is on these pages?");

        assertTrue(response.answer().contains("[Scholarship_Rules.pdf - Page 1]"));
        assertTrue(response.answer().contains("[Scholarship_Rules.pdf – Page 2]"));
        assertTrue(response.answer().contains("[Scholarship_Rules.pdf — Page 1]"));
        assertFalse(response.answer().contains("Other.pdf"));
    }

    @Test
    void nearTopPolicyDocumentsAreEvaluatedAndUseDedicatedExecutor() {
        RetrievedChunk first = chunk("Merit_Requirements.pdf", 1, 1.0,
                "Merit scholarship requires GPA of at least 8.0 and must not hold a sports scholarship.");
        RetrievedChunk near = chunk("Year_Requirements.pdf", 1, 0.97,
                "Merit scholarship students must be in year 1 to 4.");
        RetrievedChunk low = chunk("Other_Policy.pdf", 1, 0.80,
                "Other applicants need income of at least 40000.");
        List<PolicyRule> rules = List.of(
                rule("gpa", ">=", 8.0, PolicyRule.Kind.REQUIREMENT, first.filename(), 1),
                rule("sports_scholarship", "==", true, PolicyRule.Kind.EXCLUSION, first.filename(), 1),
                rule("year", ">=", 1, PolicyRule.Kind.REQUIREMENT, near.filename(), 1),
                rule("income", ">=", 40000, PolicyRule.Kind.REQUIREMENT, low.filename(), 1));
        PolicyRuleExtractor extractor = mock(PolicyRuleExtractor.class);
        when(extractor.extractRules(anyString(), anyList())).thenReturn(rules);
        DecompositionService decompositionService = decompositionFor(
                fact("gpa", 8.2, "NUMBER"), fact("sports_scholarship", true, "BOOLEAN"),
                fact("year", 2, "NUMBER"), fact("income", 50000, "NUMBER"));

        AtomicReference<List<RetrievedChunk>> scoredChunks = new AtomicReference<>();
        ScoreDecision scoreDecision = mock(ScoreDecision.class);
        when(scoreDecision.scorePolicySupport(anyList(), anyList())).thenAnswer(invocation -> {
            scoredChunks.set(List.copyOf(invocation.getArgument(0)));
            return new DecisionResult<>("score", 1.0, 1.0,
                    "[Merit_Requirements.pdf - Page 1], [Year_Requirements.pdf - Page 1]");
        });
        AtomicReference<String> decisionThread = new AtomicReference<>();
        BooleanDecision booleanDecision = mock(BooleanDecision.class);
        when(booleanDecision.evaluate(any(PolicyRule.class), any(Decomposition.Fact.class)))
                .thenAnswer(invocation -> {
                    decisionThread.set(Thread.currentThread().getName());
                    return new DecisionResult<>("boolean", true, 1.0, "rule source");
                });

        AskResponse response = pipeline(List.of(first, near, low), unavailableLlm(), extractor,
                decompositionService, booleanDecision, scoreDecision, mock(UsageEventRepository.class))
                .ask(1L, DECISION);

        assertEquals("NOT_ELIGIBLE", response.verdict());
        assertEquals(List.of("Merit_Requirements.pdf", "Year_Requirements.pdf"),
                scoredChunks.get().stream().map(RetrievedChunk::filename).distinct().toList());
        assertTrue(response.policyRules().stream().noneMatch(rule -> rule.sourceDoc().equals("Other_Policy.pdf")));
        assertTrue(decisionThread.get().startsWith("policy-decision-"));
        assertTrue(response.decisions().stream().allMatch(decision ->
                decision.rule() != null && !decision.rule().isBlank()));
        assertTrue(response.decisions().stream().anyMatch(decision ->
                decision.rule().contains("EXCLUSION") && decision.rule().contains("triggers NOT_ELIGIBLE")));
    }

    @Test
    void policySupportScoreMeasuresRuleEvidenceAndCitesOnlySupportingChunks() {
        RetrievedChunk supported = chunk("Scholarship_Rules.pdf", 1, 1.0,
                "Merit scholarship requires a GPA of at least 8.0.");
        RetrievedChunk unsupported = chunk("Other_Policy.pdf", 1, 0.9,
                "Other policy describes how to submit an application.");

        DecisionResult<Double> score = new ScoreDecision().scorePolicySupport(List.of(supported, unsupported),
                List.of(rule("gpa", ">=", 8.0, PolicyRule.Kind.REQUIREMENT, supported.filename(), 1),
                        rule("age", ">=", 18, PolicyRule.Kind.REQUIREMENT, unsupported.filename(), 1)));

        assertEquals(0.5, score.value());
        assertTrue(score.evidence().contains("Scholarship_Rules.pdf - Page 1"));
        assertFalse(score.evidence().contains("Other_Policy.pdf"));
    }

    @Test
    void generatedEligibleClaimCannotOverrideNotEligibleVerdict() {
        AskResponse response = decisionWithGeneratedAnswer(7.0, "You are eligible for the scholarship.");

        assertEquals("NOT_ELIGIBLE", response.verdict());
        assertEquals("system1", response.mode());
        assertTrue(response.notice().contains("contradicted"));
        assertTrue(response.answer().contains("required policy condition"));
    }

    @Test
    void generatedNotEligibleClaimCannotOverrideEligibleVerdict() {
        AskResponse response = decisionWithGeneratedAnswer(8.5, "You are not eligible for the scholarship.");

        assertEquals("ELIGIBLE", response.verdict());
        assertEquals("system1", response.mode());
        assertTrue(response.notice().contains("contradicted"));
        assertTrue(response.answer().contains("satisfy the applicable"));
    }

    private AskResponse decisionWithGeneratedAnswer(double gpa, String generatedAnswer) {
        RetrievedChunk source = chunk("Merit_Requirements.pdf", 1, 1.0,
                "Merit scholarship requires a GPA of at least 8.0 and students must be in year 1 to 4.");
        PolicyRule gpaRule = rule("gpa", ">=", 8.0, PolicyRule.Kind.REQUIREMENT, source.filename(), 1);
        PolicyRule yearRule = rule("year", "<=", 4, PolicyRule.Kind.REQUIREMENT, source.filename(), 1);
        PolicyRuleExtractor extractor = mock(PolicyRuleExtractor.class);
        when(extractor.extractRules(anyString(), anyList())).thenReturn(List.of(gpaRule, yearRule));
        DecompositionService decomposition = decompositionFor(fact("gpa", gpa, "NUMBER"), fact("year", 2, "NUMBER"));
        LlmClient llm = answerLlm(generatedAnswer);

        return pipeline(List.of(source), llm, extractor, decomposition, new BooleanDecision(), new ScoreDecision(),
                mock(UsageEventRepository.class)).ask(1L,
                "I'm a 2nd year student with GPA " + gpa + ", am I eligible for the scholarship?");
    }

    private AskPipeline pipeline(List<RetrievedChunk> chunks, LlmClient llm, PolicyRuleExtractor extractor,
                                DecompositionService decomposition, BooleanDecision booleanDecision,
                                ScoreDecision scoreDecision, UsageEventRepository usage) {
        RetrievalService retrieval = mock(RetrievalService.class);
        when(retrieval.retrieve(any(), anyString(), eq(5))).thenReturn(chunks);
        return new AskPipeline(retrieval, new QuestionClassifier(), booleanDecision, scoreDecision,
                new ChoiceDecision(), decomposition, extractor, llm, usage, 0.35, 1000);
    }

    private DecompositionService decompositionFor(Decomposition.Fact... facts) {
        DecompositionService service = mock(DecompositionService.class);
        Decomposition result = decomposition(List.of(facts), List.of());
        when(service.decompose(anyString(), any(), anyList(), anyList())).thenReturn(result);
        when(service.withRuleRequirements(any(), anyList())).thenAnswer(invocation -> invocation.getArgument(0));
        return service;
    }

    private Decomposition decomposition(List<Decomposition.Fact> facts, List<String> missing) {
        return new Decomposition("MULTI_CONDITION_DECISION", facts,
                List.of(Decomposition.DecisionKind.BOOLEAN, Decomposition.DecisionKind.CHOICE,
                        Decomposition.DecisionKind.SCORE), missing, "LLM");
    }

    private Decomposition.Fact fact(String name, Object value, String type) {
        JsonNode node = mapper.valueToTree(value);
        return new Decomposition.Fact(name, node, type);
    }

    private List<PolicyRule> scholarshipRules() {
        return List.of(rule("gpa", ">=", 8.0, PolicyRule.Kind.REQUIREMENT, "Scholarship_Rules.pdf", 1));
    }

    private PolicyRule rule(String field, String operator, Object value, PolicyRule.Kind kind,
                            String sourceDoc, int page) {
        return new PolicyRule(field, operator, mapper.valueToTree(value), kind, sourceDoc, page);
    }

    private RetrievedChunk scholarshipChunk() {
        return chunk("Scholarship_Rules.pdf", 1, 1.0,
                "Merit Scholarship applicants must have a GPA of at least 8.0, be in year 1 to 4, "
                        + "and not hold a conflicting full sports scholarship.");
    }

    private RetrievedChunk chunk(String file, int page, double score, String text) {
        return new RetrievedChunk(1L, 1L, file, page, 0, text, score);
    }

    private LlmClient unavailableLlm() {
        return new StubLlm(false, null);
    }

    private LlmClient answerLlm(String answer) {
        return new StubLlm(true, answer);
    }

    private static final class StubLlm implements LlmClient {
        private final boolean available;
        private final String answer;

        private StubLlm(boolean available, String answer) {
            this.available = available;
            this.answer = answer;
        }

        @Override public String generate(String systemPrompt, String context, String question) {
            return answer;
        }

        @Override public boolean isAvailable() { return available; }
    }

}
