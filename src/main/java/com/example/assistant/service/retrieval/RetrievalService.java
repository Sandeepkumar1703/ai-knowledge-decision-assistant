package com.example.assistant.service.retrieval;

import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class RetrievalService {
    private final EmbeddingClient embeddings;
    private final Map<Long, List<IndexEntry>> vectorIndexes = new ConcurrentHashMap<>();

    public RetrievalService(EmbeddingClient embeddings) { this.embeddings = embeddings; }

    private record IndexEntry(RetrievedChunk chunk, float[] vector) {}

    public void indexChunk(RetrievedChunk chunk) {
        vectorIndexes.computeIfAbsent(chunk.orgId(), ignored -> Collections.synchronizedList(new ArrayList<>()))
                .add(new IndexEntry(chunk, embeddings.embed(chunk.text())));
    }

    public void deleteDocument(Long orgId, Long documentId) {
        List<IndexEntry> entries = vectorIndexes.get(orgId);
        if (entries != null) entries.removeIf(entry -> entry.chunk().docId().equals(documentId));
    }

    public List<RetrievedChunk> retrieve(Long orgId, String question, int topK) {
        if (orgId == null) throw new IllegalArgumentException("orgId is required for retrieval");
        float[] query = embeddings.embed(question);
        Map<String, RetrievedChunk> bm25 = new LinkedHashMap<>();
        List<IndexEntry> entries = vectorIndexes.getOrDefault(orgId, List.of());

        for (IndexEntry entry : entries) {
            RetrievedChunk chunk = entry.chunk();
            double bm25Score = bm25Score(question, chunk.text());
            double vectorScore = EmbeddingClient.cosine(query, entry.vector());
            if (bm25Score <= 0.0 && vectorScore < 0.30) continue;

            double rrf = 1.0 / (60.0 + rank(entries, entry, bm25Score))
                    + 1.0 / (60.0 + rank(entries, entry, vectorScore));
            bm25.merge(chunk.docId() + ":" + chunk.page() + ":" + chunk.chunkIndex(),
                    chunk.withScore(rrf), (left, right) -> right);
        }

        List<RetrievedChunk> ranked = bm25.values().stream()
                .sorted(Comparator.comparingDouble(RetrievedChunk::score).reversed())
                .limit(topK).toList();
        if (ranked.isEmpty()) return List.of();

        double max = ranked.get(0).score();
        if (max <= 0.0) return List.of();
        return ranked.stream().map(chunk -> chunk.withScore(chunk.score() / max)).toList();
    }

    private double bm25Score(String question, String text) {
        Set<String> terms = new HashSet<>(Arrays.asList(question.toLowerCase(Locale.ROOT).split("\\s+")));
        double score = 0;
        String[] words = text.toLowerCase(Locale.ROOT).split("\\s+");
        for (String term : terms) for (String word : words) if (term.equals(word)) score += 1.0;
        return score;
    }

    private int rank(List<IndexEntry> entries, IndexEntry target, double targetScore) {
        int rank = 1;
        for (IndexEntry entry : entries) {
            double score = entry == target ? targetScore : 0;
            if (score > targetScore) rank++;
        }
        return rank;
    }
}
