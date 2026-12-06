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
    void extractsFirstThroughSixthYearInOrdinalAndNumericForms() {
        String[] words = {"first", "second", "third", "fourth", "fifth", "sixth"};
        String[] suffixes = {"st", "nd", "rd", "th", "th", "th"};
        DecompositionService service = new DecompositionService(new StubLlm(false, null), new ObjectMapper());

        for (int year = 1; year <= 6; year++) {
            List<String> phrases = List.of(words[year - 1] + "-year", words[year - 1] + " year",
                    year + suffixes[year - 1] + " year", "year " + year, "in year " + year,
                    words[year - 1] + "-year student");
            for (String phrase : phrases) {
                Decomposition decomposition = service.decompose(phrase + " with GPA 8.2 and no sports scholarship",
                        QuestionClassifier.QuestionType.MULTI_CONDITION_DECISION, List.of(), scholarshipRules());
                assertEquals(year, fact(decomposition, "year").value().asInt(), phrase);
            }
        }
    }

    @Test
    void extractsSupportedGpaPhrasings() {
        DecompositionService service = new DecompositionService(new StubLlm(false, null), new ObjectMapper());
        List<String> phrases = List.of("GPA of 8.2", "GPA of exactly 8.0", "GPA is 8", "CGPA 8.2",
                "8.2 GPA", "GPA: 8.2", "a GPA of about 8.0");
        List<Double> values = List.of(8.2, 8.0, 8.0, 8.2, 8.2, 8.2, 8.0);

        for (int i = 0; i < phrases.size(); i++) {
            Decomposition decomposition = service.decompose("I'm a second-year student with " + phrases.get(i)
                            + " and no sports scholarship",
                    QuestionClassifier.QuestionType.MULTI_CONDITION_DECISION, List.of(), scholarshipRules());
            assertEquals(values.get(i), fact(decomposition, "gpa").value().asDouble(), phrases.get(i));
        }
    }

    @Test
    void sportsScholarshipFallbackPreservesNegationAndPositiveFacts() {
        DecompositionService service = new DecompositionService(new StubLlm(false, null), new ObjectMapper());
        for (String phrase : List.of("no sports scholarship", "do not have a sports scholarship",
                "without a sports scholarship")) {
            Decomposition decomposition = service.decompose(QUESTION.replace("a sports scholarship", phrase),
                    QuestionClassifier.QuestionType.MULTI_CONDITION_DECISION, List.of(), scholarshipRules());
            assertFalse(fact(decomposition, "sports_scholarship").value().asBoolean(), phrase);
        }
        for (String phrase : List.of("already have a sports scholarship", "I have a full sports scholarship")) {
            Decomposition decomposition = service.decompose(QUESTION.replace("a sports scholarship", phrase),
                    QuestionClassifier.QuestionType.MULTI_CONDITION_DECISION, List.of(), scholarshipRules());
            assertTrue(fact(decomposition, "sports_scholarship").value().asBoolean(), phrase);
        }
    }

    @Test
    void extractedFactsAreNotRetainedAsMissing() {
        ObjectMapper mapper = new ObjectMapper();
        DecompositionService service = new DecompositionService(new StubLlm(false, null), mapper);
        Decomposition decomposition = new Decomposition("MULTI_CONDITION_DECISION",
                List.of(new Decomposition.Fact("gpa", mapper.getNodeFactory().numberNode(8.2), "NUMBER"),
                        new Decomposition.Fact("year", mapper.getNodeFactory().numberNode(2), "NUMBER")),
                List.of(Decomposition.DecisionKind.BOOLEAN), List.of("gpa", "year", "sports_scholarship"), "LLM");

        Decomposition resolved = service.withRuleRequirements(decomposition, scholarshipRules());

        assertEquals(List.of("sports_scholarship"), resolved.missingFacts());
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

    @Test
    void regexRuleExtractorSupportsRequestedThresholdAndPercentagePhrasings() {
        PolicyRuleExtractor extractor = new PolicyRuleExtractor(new StubLlm(false, null), new ObjectMapper());
        List<RuleCase> cases = List.of(
                new RuleCase("GPA is at least 8.0.", "gpa", ">=", 8.0),
                new RuleCase("GPA has minimum of 8.1.", "gpa", ">=", 8.1),
                new RuleCase("No less than 8.2 GPA is required.", "gpa", ">=", 8.2),
                new RuleCase("8.3 or more GPA is required.", "gpa", ">=", 8.3),
                new RuleCase("GPA at most 9.0.", "gpa", "<=", 9.0),
                new RuleCase("Not more than 9.1 GPA.", "gpa", "<=", 9.1),
                new RuleCase("GPA maximum of 9.2.", "gpa", "<=", 9.2),
                new RuleCase("Attendance must be at least 75 percent.", "attendance", ">=", 75.0),
                new RuleCase("At least 75% attendance is required.", "attendance", ">=", 75.0));

        for (RuleCase testCase : cases) {
            List<PolicyRule> rules = assertDoesNotThrow(() -> extractor.extractRules("policy",
                    List.of(new RetrievedChunk(1L, 1L, "Policy.pdf", 1, 0, testCase.text(), 1.0))),
                    testCase.text());
            assertTrue(rules.stream().anyMatch(rule -> rule.field().equals(testCase.field())
                    && rule.operator().equals(testCase.operator())
                    && rule.value().asDouble() == testCase.value()), testCase.text());
        }

        List<PolicyRule> rangeRules = extractor.extractRules("policy",
                List.of(new RetrievedChunk(1L, 1L, "Policy.pdf", 1, 0,
                        "GPA must be between 6.5 and 8.5.", 1.0)));
        assertTrue(rangeRules.stream().anyMatch(rule -> rule.field().equals("gpa")
                && rule.operator().equals(">=") && rule.value().asDouble() == 6.5));
        assertTrue(rangeRules.stream().anyMatch(rule -> rule.field().equals("gpa")
                && rule.operator().equals("<=") && rule.value().asDouble() == 8.5));
    }

    @Test
    void regexRuleExtractorIgnoresRenewalAndUnverifiableStandingCriteria() {
        PolicyRuleExtractor extractor = new PolicyRuleExtractor(new StubLlm(false, null), new ObjectMapper());
        List<PolicyRule> rules = extractor.extractRules("initial eligibility",
                List.of(new RetrievedChunk(1L, 1L, "Northfield.pdf", 1, 0,
                        "Initial eligibility requires a GPA of at least 3.5, second year or above, "
                                + "and good academic standing. Renewal requires a GPA of at least 3.8. "
                                + "Disciplinary status requires no active major disciplinary suspension. "
                                + "Applicants must meet every mandatory criterion. "
                                + "If a required record is missing, the application is referred for manual review.",
                        1.0)));

        assertTrue(rules.stream().anyMatch(rule -> rule.field().equals("gpa")
                && rule.operator().equals(">=") && rule.value().asDouble() == 3.5));
        assertFalse(rules.stream().anyMatch(rule -> rule.field().equals("gpa")
                && rule.value().asDouble() == 3.8));
        assertTrue(rules.stream().anyMatch(rule -> rule.field().equals("year")
                && rule.operator().equals(">=") && rule.value().asInt() == 2));
        assertTrue(rules.stream().anyMatch(rule -> rule.field().equals("active_major_disciplinary_suspension")
                && rule.kind() == PolicyRule.Kind.EXCLUSION));
        assertFalse(rules.stream().anyMatch(rule -> rule.field().contains("academic_standing")));
    }

    @Test
    void llmRuleExtractionExcludesRenewalTextAndUnverifiableStandingRules() {
        StubLlm llm = new StubLlm(true, """
                {"rules":[{"field":"good_academic_standing","operator":"==","value":true,
                "kind":"REQUIREMENT","sourceDoc":"Northfield.pdf","page":1}]}
                """);
        PolicyRuleExtractor extractor = new PolicyRuleExtractor(llm, new ObjectMapper());

        List<PolicyRule> rules = extractor.extractRules("initial eligibility",
                List.of(new RetrievedChunk(1L, 1L, "Northfield.pdf", 1, 0,
                        "Initial eligibility requires a GPA of at least 3.5. "
                                + "Renewal requires a GPA of at least 3.8. Good academic standing is checked.",
                        1.0)));

        assertFalse(llm.lastContext.contains("Renewal requires"));
        assertTrue(rules.isEmpty());
    }

    @Test
    void regexFactsSupportGradeAliasesServiceYearsPerformanceAndAttendance() {
        DecompositionService service = new DecompositionService(new StubLlm(false, null), new ObjectMapper());
        List<RuleQuestion> cases = List.of(
                new RuleQuestion("CGPA of 8.2", "gpa", 8.2),
                new RuleQuestion("grade average of 7.5", "gpa", 7.5),
                new RuleQuestion("5 years of service", "years_of_service", 5.0),
                new RuleQuestion("performance rating of 4", "performance_rating", 4.0),
                new RuleQuestion("attendance of 90 percent", "attendance", 90.0));

        for (RuleQuestion testCase : cases) {
            PolicyRule rule = new PolicyRule(testCase.field(), ">=", new ObjectMapper().valueToTree(1),
                    PolicyRule.Kind.REQUIREMENT, "Policy.pdf", 1);
            Decomposition decomposition = service.decompose("I have " + testCase.phrase(),
                    QuestionClassifier.QuestionType.MULTI_CONDITION_DECISION, List.of(), List.of(rule));
            assertEquals(testCase.value(), fact(decomposition, testCase.field()).value().asDouble(),
                    testCase.phrase());
        }
    }

    @Test
    void missingFactsStayMissingAndScholarshipNegationsRemainFalse() {
        DecompositionService service = new DecompositionService(new StubLlm(false, null), new ObjectMapper());
        PolicyRule scholarshipRule = scholarshipRules().get(2);
        for (String phrase : List.of("I do not have a sports scholarship",
                "I am without a sports scholarship", "I have no sports scholarship")) {
            Decomposition decomposition = service.decompose(phrase,
                    QuestionClassifier.QuestionType.MULTI_CONDITION_DECISION, List.of(),
                    List.of(scholarshipRule));
            assertFalse(fact(decomposition, "sports_scholarship").value().asBoolean(), phrase);
        }
        Decomposition extracted = service.decompose("I am a second-year student with GPA 8.2",
                QuestionClassifier.QuestionType.MULTI_CONDITION_DECISION, List.of(),
                List.of(scholarshipRule));
        Decomposition missing = service.withRuleRequirements(extracted, List.of(scholarshipRule));
        assertTrue(missing.missingFacts().contains("sports_scholarship"));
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

    private Decomposition.Fact fact(Decomposition decomposition, String name) {
        return decomposition.facts().stream().filter(candidate -> candidate.name().equals(name))
                .findFirst().orElseThrow(() -> new AssertionError("Missing extracted fact: " + name));
    }

    private record RuleCase(String text, String field, String operator, double value) {}
    private record RuleQuestion(String phrase, String field, double value) {}

    private static final class StubLlm implements LlmClient {
        private final boolean available;
        private final String response;
        private int calls;
        private String lastContext;

        StubLlm(boolean available, String response) {
            this.available = available;
            this.response = response;
        }

        @Override public String generate(String systemPrompt, String context, String question) {
            calls++;
            lastContext = context;
            return response;
        }

        @Override public boolean isAvailable() { return available; }
    }
}
