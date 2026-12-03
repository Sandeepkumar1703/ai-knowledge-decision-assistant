package com.example.assistant.service.retrieval;

public record RetrievedChunk(
        Long orgId,
        Long docId,
        String filename,
        int page,
        int chunkIndex,
        String text,
        double score
) {
    public RetrievedChunk withScore(double newScore) {
        return new RetrievedChunk(orgId, docId, filename, page, chunkIndex, text, newScore);
    }
}
