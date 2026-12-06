package com.example.assistant;

import com.example.assistant.domain.UsageEvent;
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
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class DecisionPipelineTests {
    private static final String SCHOLARSHIP_TEXT =
            "Merit Scholarship applicants must have a GPA of at least 8.0, be in year 1 to 4, "
                    + "and not hold a conflicting full sports scholarship.";
    private static final String SCHOLARSHIP_QUESTION =
            "I'm a 2nd year student with GPA 8.2 and a sports scholarship, am I eligible for the merit scholarship?";

    @Test
    void sportsScholarshipExclusionReturnsNotEligible() {
        AskResponse response = run(SCHOLARSHIP_QUESTION, chunk("Scholarship_Rules.pdf", SCHOLARSHIP_TEXT),
                new StubLlm(false, null), new BooleanDecision(), 1000);

        assertEquals("NOT_ELIGIBLE", response.verdict());
        assertTrue(response.decisions().stream().anyMatch(decision ->
                decision.type().equals("boolean:sports_scholarship") && Boolean.TRUE.equals(decision.value())));
        assertTrue(response.decisions().stream().filter(decision -> decision.type().equals("boolean:sports_scholarship"))
                .allMatch(decision -> decision.sourceDoc().equals("Scholarship_Rules.pdf") && decision.page() == 1));
        assertTrue(response.answer().contains("policy exclusion for sports scholarship was triggered"));
        assertFalse(response.answer().contains("PolicyRule["));
    }

    @Test
    void missingGpaReturnsNeedsReview() {
        AskResponse response = run("I'm a 2nd year student, am I eligible for the merit scholarship?",
                chunk("Scholarship_Rules.pdf", SCHOLARSHIP_TEXT), new StubLlm(false, null),
                new BooleanDecision(), 1000);

        assertEquals("NEEDS_REVIEW", response.verdict());
        assertTrue(response.decomposition().missingFacts().contains("gpa"));
    }

    @Test
    void explicitSportsScholarshipNegationsDoNotTriggerExclusion() {
        for (String phrase : List.of("I do not have a sports scholarship",
                "I have no sports scholarship")) {
            AskResponse response = run("I'm a 2nd year student with GPA 8.2; " + phrase
                            + ", am I eligible for the merit scholarship?",
                    chunk("Scholarship_Rules.pdf", SCHOLARSHIP_TEXT), new StubLlm(false, null),
                    new BooleanDecision(), 1000);

            assertEquals("ELIGIBLE", response.verdict(), phrase);
            assertTrue(response.decisions().stream().anyMatch(decision ->
                    decision.type().equals("boolean:sports_scholarship") && Boolean.FALSE.equals(decision.value())));
        }
    }

    @Test
    void missingSportsScholarshipFactRequiresReview() {
        AskResponse response = run("I'm a 2nd year student with GPA 8.2, am I eligible for the merit scholarship?",
                chunk("Scholarship_Rules.pdf", SCHOLARSHIP_TEXT), new StubLlm(false, null),
                new BooleanDecision(), 1000);

        assertEquals("NEEDS_REVIEW", response.verdict());
        assertTrue(response.decomposition().missingFacts().contains("sports_scholarship"));
        assertFalse(response.decomposition().missingFacts().contains("year"));
        assertFalse(response.decomposition().missingFacts().contains("gpa"));
        assertTrue(response.answer().contains("sports scholarship status"));
        assertFalse(response.answer().contains("year of study"));
        assertFalse(response.answer().contains("GPA"));
    }

    @Test
    void unsupportedPolicyRuleNeverProducesEligibleVerdict() {
        for (String policy : List.of(
                "Applicants must be enrolled as full-time students.",
                "Applicants must have a GPA of at least 8.0 and be enrolled as full-time students.")) {
            AskResponse response = run("I'm a second-year student with GPA 8.2, am I eligible?",
                    chunk("Scholarship_Rules.pdf", policy), new StubLlm(false, null),
                    new BooleanDecision(), 1000);

            assertEquals("NEEDS_REVIEW", response.verdict(), policy);
            assertFalse(response.answered(), policy);
        }
    }

    @Test
    void llmAnswerStillNamesFactsMissingForReview() {
        AskResponse response = run("I'm a second-year student with GPA 8.2, am I eligible for the merit scholarship?",
                chunk("Scholarship_Rules.pdf", SCHOLARSHIP_TEXT), new StubLlm(true, "unused"),
                new BooleanDecision(), 1000);

        assertEquals("NEEDS_REVIEW", response.verdict());
        assertTrue(response.answer().contains("sports scholarship status"));
    }

    @Test
    void requestedScholarshipQuestionsProduceExpectedVerdicts() {
        List<VerdictCase> cases = List.of(
                new VerdictCase("I'm a second-year student with GPA 8.2 and no sports scholarship; am I eligible for the merit scholarship?",
                        "ELIGIBLE"),
                new VerdictCase("I'm a second-year student with GPA 8.2 and a full sports scholarship; am I eligible for the merit scholarship?",
                        "NOT_ELIGIBLE"),
                new VerdictCase("I'm a third-year student with GPA 7.2 and no sports scholarship; am I eligible for the merit scholarship?",
                        "NOT_ELIGIBLE"),
                new VerdictCase("I'm a fifth-year student with GPA 9.0 and no sports scholarship; am I eligible for the merit scholarship?",
                        "NOT_ELIGIBLE"),
                new VerdictCase("I'm a fourth-year student with GPA of exactly 8.0 and no sports scholarship; am I eligible for the merit scholarship?",
                        "ELIGIBLE"),
                new VerdictCase("I'm a second-year student with GPA 8.2 only; am I eligible for the merit scholarship?",
                        "NEEDS_REVIEW"));

        for (VerdictCase testCase : cases) {
            AskResponse response = run(testCase.question(), chunk("Scholarship_Rules.pdf", SCHOLARSHIP_TEXT),
                    new StubLlm(false, null), new BooleanDecision(), 1000);
            assertEquals(testCase.verdict(), response.verdict(), testCase.question());
            if (testCase.verdict().equals("NEEDS_REVIEW")) {
                assertTrue(response.answer().contains("sports scholarship status"));
            }
        }
    }

    @Test
    void extractiveAnswerOmitsPrefixAndLimitsPassagesAndReferences() {
        List<RetrievedChunk> chunks = List.of(
                chunkAt("Scholarship_Rules.pdf", 1,
                        "The merit scholarship is for eligible students. Applicants need a GPA of 8.0. "
                                + "The unrelated campus cafeteria closes at six.", 1.0),
                chunkAt("Scholarship_Rules.pdf", 2, "Second page says GPA must be 8.0.", 0.9),
                chunkAt("Scholarship_Rules.pdf", 3, "Less relevant page has unrelated details.", 0.8));

        AskResponse response = run("What GPA is required for the merit scholarship?", chunks,
                new StubLlm(false, null));

        assertFalse(response.answer().startsWith("EXTRACTIVE MODE:"));
        assertTrue(response.answer().contains("GPA of 8.0."));
        assertTrue(response.answer().contains("[Scholarship_Rules.pdf - Page 1]"));
        assertFalse(response.answer().contains("cafeteria"));
        assertFalse(response.answer().contains("Second page"));
        assertFalse(response.answer().contains("Less relevant"));
        assertEquals(2, response.answer().split("\\[Scholarship_Rules").length - 1);
        assertEquals(List.of(1), response.references().stream().map(AskResponse.Reference::page).toList());
    }

    @Test
    void extractiveProcedureAnswerIncludesEveryStepFromTheMatchingSequence() {
        RetrievedChunk procedure = chunkAt("Northfield.pdf", 2,
                "Unrelated overview. 1. Sign in to the Northfield portal. "
                        + "2. Open Financial Aid. 3. Complete the application form. "
                        + "4. Upload the latest official transcript. 6. Review notifications.",
                1.0);

        AskResponse response = run("How do I apply for the Merit Scholarship?", List.of(procedure),
                new StubLlm(false, null));

        assertTrue(response.answer().contains("1. Sign in to the Northfield portal."));
        assertTrue(response.answer().contains("2. Open Financial Aid."));
        assertTrue(response.answer().contains("3. Complete the application form."));
        assertTrue(response.answer().contains("4. Upload the latest official transcript."));
        assertFalse(response.answer().contains("Unrelated overview."));
        assertFalse(response.answer().contains("Review notifications."));
        assertEquals(1, response.references().size());
    }

    @Test
    void firstYearEligibilityAnswerPrefersTheExplicitYearThreshold() {
        RetrievedChunk scholarship = chunkAt("Northfield.pdf", 3,
                "The standard requirement is second year or above. "
                        + "A first-year student asked about the Merit Scholarship policy. "
                        + "Applicants need a minimum GPA of 3.5.",
                1.0);

        AskResponse response = run("Can a first-year student apply for the Merit Scholarship?",
                List.of(scholarship), new StubLlm(false, null));

        assertTrue(response.answer().contains("second year or above"));
    }

    @Test
    void referencesIncludeOnlyChunksCitedByTheAnswer() {
        List<RetrievedChunk> chunks = List.of(
                chunkAt("Scholarship_Rules.pdf", 1, "First page.", 1.0),
                chunkAt("Scholarship_Rules.pdf", 2, "Second page.", 0.9),
                chunkAt("Scholarship_Rules.pdf", 3, "Third page.", 0.8));

        AskResponse response = run("What does the scholarship policy say?", chunks,
                new StubLlm(true, "unused"));

        assertEquals(1, response.references().size());
        assertEquals(1, response.references().get(0).page());
    }

    @Test
    void uncitedDecisionReferencesHighestScoringChunkFromSelectedDocument() {
        List<RetrievedChunk> chunks = List.of(
                chunkAt("Scholarship_Rules.pdf", 1, SCHOLARSHIP_TEXT, 0.7),
                chunkAt("Scholarship_Rules.pdf", 2, SCHOLARSHIP_TEXT, 0.9));

        AskResponse response = run("I'm a second-year student with GPA 8.2, am I eligible for the merit scholarship?",
                chunks, new StubLlm(false, null));

        assertEquals("NEEDS_REVIEW", response.verdict());
        assertEquals(1, response.references().size());
        assertEquals(2, response.references().get(0).page());
    }

    @Test
    void carePlusLeavePolicyUsesItsExtractedThreshold() {
        RetrievedChunk leave = chunk("Leave_Policy.pdf",
                "Employees receive 12 weeks of medical leave.");

        AskResponse withinLimit = run("I am requesting 10 weeks of medical leave, am I eligible?",
                leave, new StubLlm(false, null), new BooleanDecision(), 1000);
        AskResponse overLimit = run("I am requesting 13 weeks of medical leave, am I eligible?",
                leave, new StubLlm(false, null), new BooleanDecision(), 1000);

        assertEquals("ELIGIBLE", withinLimit.verdict());
        assertEquals("NOT_ELIGIBLE", overLimit.verdict());
        assertTrue(overLimit.policyRules().stream().anyMatch(rule ->
                rule.field().equals("medical_leave_weeks") && rule.sourceDoc().equals("Leave_Policy.pdf")));
    }

    @Test
    void sameFactsAndRulesGiveSameVerdictWithLlmAndRegexFallback() {
        String decomposition = """
                {"questionType":"MULTI_CONDITION_DECISION",
                 "facts":[{"name":"gpa","value":8.2,"type":"NUMBER"},
                          {"name":"year","value":2,"type":"NUMBER"},
                          {"name":"sports_scholarship","value":true,"type":"BOOLEAN"}],
                 "decisionsNeeded":["BOOLEAN","CHOICE","SCORE"],"missingFacts":[]}
                """;
        String rules = """
                {"rules":[
                  {"field":"gpa","operator":">=","value":8.0,"kind":"REQUIREMENT","sourceDoc":"Scholarship_Rules.pdf","page":1},
                  {"field":"year","operator":">=","value":1,"kind":"REQUIREMENT","sourceDoc":"Scholarship_Rules.pdf","page":1},
                  {"field":"year","operator":"<=","value":4,"kind":"REQUIREMENT","sourceDoc":"Scholarship_Rules.pdf","page":1},
                  {"field":"sports_scholarship","operator":"==","value":true,"kind":"EXCLUSION","sourceDoc":"Scholarship_Rules.pdf","page":1}
                ]}
                """;
        AskResponse withLlm = run(SCHOLARSHIP_QUESTION, chunk("Scholarship_Rules.pdf", SCHOLARSHIP_TEXT),
                new StubLlm(true, decomposition, rules), new BooleanDecision(), 1000);
        AskResponse fallback = run(SCHOLARSHIP_QUESTION, chunk("Scholarship_Rules.pdf", SCHOLARSHIP_TEXT),
                new StubLlm(false, null), new BooleanDecision(), 1000);

        assertEquals("LLM", withLlm.decomposition().source());
        assertEquals("REGEX_FALLBACK", fallback.decomposition().source());
        assertEquals(withLlm.verdict(), fallback.verdict());
        assertEquals("NOT_ELIGIBLE", withLlm.verdict());
    }

    @Test
    void decisionFutureFailureReturnsNeedsReviewAndRecordsUsage() {
        BooleanDecision failing = mock(BooleanDecision.class);
        when(failing.evaluate(any(PolicyRule.class), any(Decomposition.Fact.class)))
                .thenThrow(new IllegalStateException("decision failure"));
        UsageEventRepository usage = mock(UsageEventRepository.class);
        AskResponse response = run(SCHOLARSHIP_QUESTION, chunk("Scholarship_Rules.pdf", SCHOLARSHIP_TEXT),
                new StubLlm(false, null), failing, 1000, usage);

        assertEquals("NEEDS_REVIEW", response.verdict());
        assertFalse(response.answered());
        assertTrue(response.answer().contains("contact a human reviewer"));
        verify(usage, times(2)).save(any(UsageEvent.class));
    }

    @Test
    void decisionFutureTimeoutReturnsNeedsReview() {
        BooleanDecision slow = mock(BooleanDecision.class);
        when(slow.evaluate(any(PolicyRule.class), any(Decomposition.Fact.class))).thenAnswer(invocation -> {
            TimeUnit.MILLISECONDS.sleep(200);
            return new DecisionResult<>("boolean", true, 1.0, "test");
        });
        AskResponse response = run(SCHOLARSHIP_QUESTION, chunk("Scholarship_Rules.pdf", SCHOLARSHIP_TEXT),
                new StubLlm(false, null), slow, 10);

        assertEquals("NEEDS_REVIEW", response.verdict());
        assertTrue(response.answer().contains("contact a human reviewer"));
    }

    private AskResponse run(String question, RetrievedChunk chunk, LlmClient llm,
                            BooleanDecision booleanDecision, long timeoutMs) {
        return run(question, List.of(chunk), llm, booleanDecision, timeoutMs, mock(UsageEventRepository.class));
    }

    private AskResponse run(String question, RetrievedChunk chunk, LlmClient llm,
                            BooleanDecision booleanDecision, long timeoutMs, UsageEventRepository usage) {
        return run(question, List.of(chunk), llm, booleanDecision, timeoutMs, usage);
    }

    private AskResponse run(String question, List<RetrievedChunk> chunks, LlmClient llm) {
        return run(question, chunks, llm, new BooleanDecision(), 1000, mock(UsageEventRepository.class));
    }

    private AskResponse run(String question, List<RetrievedChunk> chunks, LlmClient llm,
                            BooleanDecision booleanDecision, long timeoutMs, UsageEventRepository usage) {
        RetrievalService retrieval = mock(RetrievalService.class);
        when(retrieval.retrieve(any(), eq(question), eq(5))).thenReturn(chunks);
        ObjectMapper mapper = new ObjectMapper();
        return new AskPipeline(retrieval, new QuestionClassifier(), booleanDecision, new ScoreDecision(),
                new ChoiceDecision(), new DecompositionService(llm, mapper),
                new PolicyRuleExtractor(llm, mapper), llm, usage, 0.35, timeoutMs)
                .ask(77L, question);
    }

    private RetrievedChunk chunk(String filename, String text) {
        return new RetrievedChunk(77L, 15L, filename, 1, 0, text, 1.0);
    }

    private RetrievedChunk chunkAt(String filename, int page, String text, double score) {
        return new RetrievedChunk(77L, 15L, filename, page, 0, text, score);
    }

    private record VerdictCase(String question, String verdict) {}

    private static final class StubLlm implements LlmClient {
        private final boolean available;
        private final String decomposition;
        private final String rules;

        StubLlm(boolean available, String sharedResponse) {
            this(available, sharedResponse, sharedResponse);
        }

        StubLlm(boolean available, String decomposition, String rules) {
            this.available = available;
            this.decomposition = decomposition;
            this.rules = rules;
        }

        @Override
        public String generate(String systemPrompt, String context, String question) {
            if (!available) return "EXTRACTIVE MODE: " + context;
            if (systemPrompt.startsWith("Extract only explicit policy rules")) return rules;
            if (systemPrompt.startsWith("Analyze the decision question")) return decomposition;
            return "The policy result is grounded in the source. [Scholarship_Rules.pdf - Page 1]";
        }

        @Override public boolean isAvailable() { return available; }
    }
}
