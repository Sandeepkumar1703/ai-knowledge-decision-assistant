package com.example.assistant.service.pipeline;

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
        String notice
) {
    public record Reference(String file, int page, String snippet) {}
    public record DecisionView(String type, Object value, double confidence, String evidence) {}
}
