package com.example.assistant.service.decision;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

public record Decomposition(
        String questionType,
        List<Fact> facts,
        List<DecisionKind> decisionsNeeded,
        List<String> missingFacts,
        String source
) {
    public Decomposition {
        facts = List.copyOf(facts);
        decisionsNeeded = List.copyOf(decisionsNeeded);
        missingFacts = List.copyOf(missingFacts);
    }

    public Decomposition withMissingFacts(List<String> missing) {
        return new Decomposition(questionType, facts, decisionsNeeded, missing, source);
    }

    public record Fact(String name, JsonNode value, String type) {}

    public enum DecisionKind { BOOLEAN, CHOICE, SCORE }
}
