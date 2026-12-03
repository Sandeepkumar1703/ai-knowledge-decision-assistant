package com.example.assistant.service.decision;

import org.springframework.stereotype.Component;

@Component
public class ChoiceDecision implements Decision<String> {
    @Override
    public DecisionResult<String> decide(DecisionInput in) {
        if (in.chunks().isEmpty()) return new DecisionResult<>("choice", "NEEDS_REVIEW", 0.0, "No policy category found");
        String category = in.question().toLowerCase().contains("merit") ? "MERIT_SCHOLARSHIP" : "GENERAL_POLICY";
        return new DecisionResult<>("choice", category, 0.9, in.chunks().get(0).filename());
    }
}
