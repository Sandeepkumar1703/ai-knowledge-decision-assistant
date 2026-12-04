package com.example.assistant;

import com.example.assistant.service.classifier.QuestionClassifier;
import com.example.assistant.service.decision.Decomposition;
import com.example.assistant.service.decision.DecompositionService;
import com.example.assistant.service.llm.LlmClient;
import com.example.assistant.service.policy.PolicyRule;
import com.example.assistant.service.policy.PolicyRuleExtractor;
import com.example.assistant.service.retrieval.RetrievedChunk;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DecompositionServiceTests {
    private static final String QUESTION =
            "I'm a 2nd year student with GPA 8.2 and a sports scholarship, am I eligible for the merit scholarship?";
    private static final String VALID_JSON = """
            {"questionType":"MULTI_CONDITION_DECISION",
             "facts":[{"name":"gpa","value":8.2,"type":"NUMBER"},
                      {"name":"year","value":2,"type":"NUMBER"}],
             "decisionsNeeded":["BOOLEAN","SCORE"],"missingFacts":[]}
            """;

    @Test
    void acceptsValidStrictLlmJson() {
        StubLlm llm = new StubLlm(true, VALID_JSON);
        Decomposition decomposition = new DecompositionService(llm, new ObjectMapper())
                .decompose(QUESTION, QuestionClassifier.QuestionType.MULTI_CONDITION_DECISION, List.of(), List.of());

        assertEquals("LLM", decomposition.source());
        assertEquals(2, decomposition.facts().size());
        assertEquals(8.2, decomposition.facts().get(0).value().asDouble());
    }

    @Test
    void invalidJsonFallsBackToRegexFacts() {
        StubLlm llm = new StubLlm(true, "{\"questionType\":\"MULTI_CONDITION_DECISION\",\"unexpected\":true}");
        Decomposition decomposition = new DecompositionService(llm, new ObjectMapper())
                .decompose(QUESTION, QuestionClassifier.QuestionType.MULTI_CONDITION_DECISION,
                        List.of(), scholarshipRules());

        assertEquals("REGEX_FALLBACK", decomposition.source());
        assertTrue(decomposition.facts().stream().anyMatch(fact -> fact.name().equals("gpa") && fact.value().asDouble() == 8.2));
        assertTrue(decomposition.facts().stream().anyMatch(fact -> fact.name().equals("sports_scholarship") && fact.value().asBoolean()));
    }

    @Test
    void noKeyUsesRegexFallbackWithoutCallingLlm() {
        StubLlm llm = new StubLlm(false, null);
        Decomposition decomposition = new DecompositionService(llm, new ObjectMapper())
                .decompose(QUESTION, QuestionClassifier.QuestionType.MULTI_CONDITION_DECISION,
                        List.of(), scholarshipRules());

        assertEquals("REGEX_FALLBACK", decomposition.source());
        assertEquals(0, llm.calls);
        assertTrue(decomposition.facts().stream().anyMatch(fact -> fact.name().equals("year") && fact.value().asInt() == 2));
    }

    @Test
    void regexRuleExtractorHandlesScholarshipAndCarePlusLeaveRules() {
        ObjectMapper mapper = new ObjectMapper();
        PolicyRuleExtractor extractor = new PolicyRuleExtractor(new StubLlm(false, null), mapper);
        List<PolicyRule> scholarship = extractor.extractRules(QUESTION,
                List.of(new RetrievedChunk(1L, 1L, "Scholarship_Rules.pdf", 1, 0,
                        "Merit Scholarship applicants must have a GPA of at least 8.0, be in year 1 to 4, "
                                + "and not hold a conflicting full sports scholarship.", 1.0)));
        List<PolicyRule> leave = extractor.extractRules("I am requesting 13 weeks of medical leave, am I eligible?",
                List.of(new RetrievedChunk(2L, 2L, "Leave_Policy.pdf", 1, 0,
                        "Employees receive 12 weeks of medical leave.", 1.0)));

        assertTrue(scholarship.stream().anyMatch(rule -> rule.field().equals("sports_scholarship")
                && rule.kind() == PolicyRule.Kind.EXCLUSION));
        assertTrue(scholarship.stream().anyMatch(rule -> rule.field().equals("gpa") && rule.operator().equals(">=")));
        assertTrue(leave.stream().anyMatch(rule -> rule.field().equals("medical_leave_weeks")
                && rule.operator().equals("<=")));
    }

    private List<PolicyRule> scholarshipRules() {
        ObjectMapper mapper = new ObjectMapper();
        return List.of(new PolicyRule("gpa", ">=", mapper.getNodeFactory().numberNode(8.0),
                        PolicyRule.Kind.REQUIREMENT, "Scholarship_Rules.pdf", 1),
                new PolicyRule("year", "<=", mapper.getNodeFactory().numberNode(4),
                        PolicyRule.Kind.REQUIREMENT, "Scholarship_Rules.pdf", 1),
                new PolicyRule("sports_scholarship", "==", mapper.getNodeFactory().booleanNode(true),
                        PolicyRule.Kind.EXCLUSION, "Scholarship_Rules.pdf", 1));
    }

    private static final class StubLlm implements LlmClient {
        private final boolean available;
        private final String response;
        private int calls;

        StubLlm(boolean available, String response) {
            this.available = available;
            this.response = response;
        }

        @Override public String generate(String systemPrompt, String context, String question) {
            calls++;
            return response;
        }

        @Override public boolean isAvailable() { return available; }
    }
}
