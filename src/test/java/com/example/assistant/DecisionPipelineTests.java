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
    }

    @Test
    void carePlusLeavePolicyUsesItsExtractedThreshold() {
        RetrievedChunk leave = chunk("Leave_Policy.pdf",
                "Employees receive 12 weeks of medical leave. Requests require a healthcare provider form.");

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
        return run(question, chunk, llm, booleanDecision, timeoutMs, mock(UsageEventRepository.class));
    }

    private AskResponse run(String question, RetrievedChunk chunk, LlmClient llm,
                            BooleanDecision booleanDecision, long timeoutMs, UsageEventRepository usage) {
        RetrievalService retrieval = mock(RetrievalService.class);
        when(retrieval.retrieve(any(), eq(question), eq(5))).thenReturn(List.of(chunk));
        ObjectMapper mapper = new ObjectMapper();
        return new AskPipeline(retrieval, new QuestionClassifier(), booleanDecision, new ScoreDecision(),
                new ChoiceDecision(), new DecompositionService(llm, mapper),
                new PolicyRuleExtractor(llm, mapper), llm, usage, 0.35, timeoutMs)
                .ask(77L, question);
    }

    private RetrievedChunk chunk(String filename, String text) {
        return new RetrievedChunk(77L, 15L, filename, 1, 0, text, 1.0);
    }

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
