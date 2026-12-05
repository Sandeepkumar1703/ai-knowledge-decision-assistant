package com.example.assistant.service.decision;

import com.example.assistant.service.policy.PolicyRule;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

@Component
public class BooleanDecision implements Decision<Boolean> {
    @Override
    public DecisionResult<Boolean> decide(DecisionInput in) {
        if (in.userFact() == null || in.threshold() == null)
            return new DecisionResult<>("boolean", null, 0.0, "Missing fact or policy threshold");
        double fact;
        try { fact = Double.parseDouble(in.userFact().toString()); }
        catch (NumberFormatException ex) { return new DecisionResult<>("boolean", null, 0.0, "Fact is not numeric"); }
        boolean value = switch (in.operator()) {
            case "<=", "le" -> fact <= in.threshold();
            case "==", "eq" -> Double.compare(fact, in.threshold()) == 0;
            case "not-in", "!in" -> fact != in.threshold();
            default -> fact >= in.threshold();
        };
        String source = in.chunks().isEmpty() ? "No retrieved source" :
                in.chunks().get(0).filename() + " — Page " + in.chunks().get(0).page();
        return new DecisionResult<>("boolean", value, 1.0, source);
    }

    public DecisionResult<Boolean> evaluate(PolicyRule rule, Decomposition.Fact fact) {
        String evidence = rule.sourceDoc() + " — Page " + rule.page();
        if (fact == null) return new DecisionResult<>("boolean:" + rule.field(), null, 0.0,
                "Missing fact; " + evidence);
        JsonNode actual = fact.value();
        JsonNode expected = rule.value();
        if (actual == null || actual.isNull()) {
            return new DecisionResult<>("boolean:" + rule.field(), null, 0.0, "Missing fact; " + evidence);
        }
        try {
            boolean value = switch (rule.operator()) {
                case ">=" -> compare(actual, expected) >= 0;
                case "<=" -> compare(actual, expected) <= 0;
                case "==" -> equalsValue(actual, expected);
                case "!=" -> !equalsValue(actual, expected);
                case "IN" -> expected.isArray() && contains(expected, actual);
                default -> throw new IllegalArgumentException("Unsupported policy operator");
            };
            // A definite rule evaluation has confidence 1.0; missing or un-evaluable facts have 0.0.
            return new DecisionResult<>("boolean:" + rule.field(), value, 1.0, evidence);
        } catch (RuntimeException ex) {
            return new DecisionResult<>("boolean:" + rule.field(), null, 0.0,
                    "Fact could not be evaluated; " + evidence);
        }
    }

    private int compare(JsonNode actual, JsonNode expected) {
        if (actual.isNumber() && expected.isNumber()) {
            return actual.decimalValue().compareTo(expected.decimalValue());
        }
        if (actual.isTextual() && expected.isTextual()) {
            return actual.asText().compareToIgnoreCase(expected.asText());
        }
        throw new IllegalArgumentException("Incompatible fact and rule values");
    }

    private boolean equalsValue(JsonNode actual, JsonNode expected) {
        if (actual.isNumber() && expected.isNumber()) {
            return actual.decimalValue().compareTo(expected.decimalValue()) == 0;
        }
        if (actual.isTextual() && expected.isTextual()) {
            return actual.asText().trim().equalsIgnoreCase(expected.asText().trim());
        }
        return actual.equals(expected);
    }

    private boolean contains(JsonNode expected, JsonNode actual) {
        for (JsonNode candidate : expected) {
            if (equalsValue(actual, candidate)) return true;
        }
        return false;
    }
}
