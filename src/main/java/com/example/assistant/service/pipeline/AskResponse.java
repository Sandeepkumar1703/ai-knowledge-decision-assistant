package com.example.assistant.service.pipeline;

import com.example.assistant.service.decision.Decomposition;
import com.example.assistant.service.policy.PolicyRule;
import com.example.assistant.service.retrieval.RetrievedChunk;
import java.util.List;

public record AskResponse(
        String answer,
        List<Reference> references,
        String questionType,
        List<DecisionView> decisions,
        String verdict,
        boolean answered,
        String mode,
        String notice,
        Decomposition decomposition,
        List<PolicyRule> policyRules,
        boolean extractiveFallback
) {
    public record Reference(String file, int page, String snippet) {}
    public record DecisionView(String type, Object value, double confidence, String evidence,
                           String sourceDoc, Integer page, String rule) {
    public DecisionView(String type, Object value, double confidence, String evidence,
                        String sourceDoc, Integer page) {
        this(type, value, confidence, evidence, sourceDoc, page, null);
    }
}
}
