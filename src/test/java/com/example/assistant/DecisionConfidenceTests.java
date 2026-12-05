package com.example.assistant;

import com.example.assistant.service.decision.BooleanDecision;
import com.example.assistant.service.decision.ChoiceDecision;
import com.example.assistant.service.decision.Decomposition;
import com.example.assistant.service.decision.DecisionInput;
import com.example.assistant.service.decision.DecisionResult;
import com.example.assistant.service.policy.PolicyRule;
import com.example.assistant.service.retrieval.RetrievedChunk;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DecisionConfidenceTests {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void choiceConfidenceIsNormalizedDocumentScoreMargin() {
        ChoiceDecision choice = new ChoiceDecision();
        List<RetrievedChunk> chunks = List.of(
                chunk("top.pdf", 0.9),
                chunk("runner-up.pdf", 0.6));
        List<PolicyRule> rules = List.of(
                rule("gpa", 8.0, "top.pdf"),
                rule("year", 2.0, "runner-up.pdf"));

        DecisionResult<String> result = choice.selectPolicy("policy", rules, chunks);

        assertEquals(1.0 / 3.0, result.confidence(), 1e-9);
        assertEquals(1.0 / 3.0,
                choice.decide(new DecisionInput("policy", chunks, null, null, null, null)).confidence(), 1e-9);
    }

    @Test
    void choiceConfidenceIsOneWhenThereIsOnlyOneCandidateDocument() {
        DecisionResult<String> result = new ChoiceDecision().selectPolicy("policy",
                List.of(rule("gpa", 8.0, "one.pdf")), List.of(chunk("one.pdf", 0.25)));

        assertEquals(1.0, result.confidence());
    }

    @Test
    void booleanConfidenceIsOneForDefinitePassOrFailAndZeroForMissingFact() {
        BooleanDecision decision = new BooleanDecision();
        PolicyRule rule = rule("gpa", 8.0, "policy.pdf");

        assertEquals(1.0, decision.evaluate(rule, fact(8.5)).confidence());
        assertEquals(1.0, decision.evaluate(rule, fact(7.5)).confidence());
        assertEquals(0.0, decision.evaluate(rule, null).confidence());
        assertEquals(1.0, decision.decide(new DecisionInput("gpa", List.of(), "gpa", ">=", 8.0, 8.5))
                .confidence());
        assertEquals(0.0, decision.decide(new DecisionInput("gpa", List.of(), "gpa", ">=", 8.0, null))
                .confidence());
    }

    private RetrievedChunk chunk(String filename, double score) {
        return new RetrievedChunk(1L, 1L, filename, 1, 0, "policy content", score);
    }

    private PolicyRule rule(String field, double value, String source) {
        return new PolicyRule(field, ">=", mapper.valueToTree(value), PolicyRule.Kind.REQUIREMENT, source, 1);
    }

    private Decomposition.Fact fact(double value) {
        return new Decomposition.Fact("gpa", mapper.valueToTree(value), "NUMBER");
    }
}
