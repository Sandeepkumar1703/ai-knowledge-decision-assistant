package com.example.assistant.service.decision;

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
        return new DecisionResult<>("boolean", value, in.chunks().isEmpty() ? 0.0 : 0.95, source);
    }
}
