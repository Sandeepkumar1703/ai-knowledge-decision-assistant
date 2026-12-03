package com.example.assistant.service.decision;

import org.springframework.stereotype.Component;

@Component
public class ScoreDecision implements Decision<Double> {
    @Override
    public DecisionResult<Double> decide(DecisionInput in) {
        double score = in.chunks().stream().mapToDouble(chunk -> Math.min(1.0, chunk.score())).average().orElse(0.0);
        return new DecisionResult<>("score", score, score, "Normalized retrieval support");
    }
}
