package com.example.assistant.service.retrieval;

import com.example.assistant.domain.KnowledgeChunk;
import com.example.assistant.repository.KnowledgeChunkRepository;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class RetrievalService {
    private static final Set<String> STOP_WORDS = Set.of(
            "a", "an", "and", "are", "as", "at", "be", "been", "but", "by", "can", "could",
            "did", "do", "does", "for", "from", "had", "has", "have", "he", "her", "here",
            "hers", "him", "his", "how", "i", "if", "in", "into", "is", "it", "its", "me",
            "my", "of", "on", "or", "our", "ours", "she", "that", "the", "their", "them",
            "these", "they", "this", "those", "to", "too", "us", "was", "we", "were", "what",
            "when", "where", "which", "who", "whom", "whose", "why", "will", "with", "would",
            "you", "your", "am", "already", "eligible", "eligibility", "fifth", "first", "fourth",
            "full", "sixth", "exactly", "maximum", "minimum", "required",
            "apply", "no", "not", "second", "student", "third", "without", "year");
    private final EmbeddingClient embeddings;
    private final KnowledgeChunkRepository chunks;
    private final double relevanceThreshold;
    private final Map<Long, List<IndexEntry>> vectorIndexes = new ConcurrentHashMap<>();

    public RetrievalService(EmbeddingClient embeddings, KnowledgeChunkRepository chunks,
                            @org.springframework.beans.factory.annotation.Value(
                                    "${app.retrieval.confidence-threshold:0.75}") double relevanceThreshold) {
        this.embeddings = embeddings;
        this.chunks = chunks;
        this.relevanceThreshold = relevanceThreshold;
    }

    private record IndexEntry(RetrievedChunk chunk, float[] vector) {}
    private record ScoredEntry(IndexEntry entry, double lexicalScore, double vectorScore,
                               RelevanceSignals signals) {}
    public record RelevanceSignals(double salientTermCoverage, double embeddingSimilarity, boolean accepted) {}

    @PostConstruct
    public void rebuildIndex() {
        vectorIndexes.clear();
        for (KnowledgeChunk stored : chunks.findAllByOrderByIdAsc()) {
            addToMemory(new RetrievedChunk(stored.getOrgId(), stored.getDocumentId(), stored.getFilename(),
                    stored.getPage(), stored.getChunkIndex(), stored.getText(), 0.0));
        }
    }

    public void indexChunk(RetrievedChunk chunk) {
        chunks.save(new KnowledgeChunk(chunk.orgId(), chunk.docId(), chunk.filename(), chunk.page(),
                chunk.chunkIndex(), chunk.text()));
        addToMemory(chunk);
    }

    private void addToMemory(RetrievedChunk chunk) {
        vectorIndexes.computeIfAbsent(chunk.orgId(), ignored -> Collections.synchronizedList(new ArrayList<>()))
                .add(new IndexEntry(chunk, embeddings.embed(chunk.text())));
    }

    public void deleteDocument(Long orgId, Long documentId) {
        chunks.deleteByOrgIdAndDocumentId(orgId, documentId);
        removeDocumentFromMemory(orgId, documentId);
    }

    public void removeDocumentFromMemory(Long orgId, Long documentId) {
        List<IndexEntry> entries = vectorIndexes.get(orgId);
        if (entries != null) entries.removeIf(entry -> entry.chunk().docId().equals(documentId));
    }

    public List<RetrievedChunk> retrieve(Long orgId, String question, int topK) {
        if (orgId == null) throw new IllegalArgumentException("orgId is required for retrieval");
        float[] query = embeddings.embed(question);
        Set<String> queryTerms = meaningfulTokens(question);
        if (queryTerms.isEmpty()) return List.of();
        Map<String, RetrievedChunk> rankedChunks = new LinkedHashMap<>();
        Map<String, Double> confidenceByChunk = new HashMap<>();
        List<IndexEntry> entries = vectorIndexes.getOrDefault(orgId, List.of());
        List<ScoredEntry> candidates = new ArrayList<>();

        for (IndexEntry entry : entries) {
            RetrievedChunk chunk = entry.chunk();
            double lexicalScore = bm25Score(question, chunk.text());
            double vectorScore = EmbeddingClient.cosine(query, entry.vector());
            RelevanceSignals signals = relevanceSignals(queryTerms, entry, vectorScore);
            if (!signals.accepted()) continue;
            candidates.add(new ScoredEntry(entry, lexicalScore, vectorScore, signals));
        }

        for (ScoredEntry candidate : candidates) {
            double rrf = 1.0 / (60.0 + rank(candidates, candidate, true))
                    + 1.0 / (60.0 + rank(candidates, candidate, false));
            RetrievedChunk chunk = candidate.entry().chunk();
            String key = chunkKey(chunk);
            rankedChunks.merge(key,
                    chunk.withScore(rrf), (left, right) -> right);
            confidenceByChunk.merge(key, Math.max(candidate.signals().salientTermCoverage(),
                    candidate.signals().embeddingSimilarity()), Math::max);
        }

        List<RetrievedChunk> ranked = rankedChunks.values().stream()
                .sorted(Comparator.comparingDouble(RetrievedChunk::score).reversed())
                .limit(topK).toList();
        if (ranked.isEmpty()) return List.of();
        return ranked.stream().map(chunk -> chunk.withScore(
                confidenceByChunk.getOrDefault(chunkKey(chunk), 0.0))).toList();
    }

    public List<RetrievedChunk> includeMatchedDocumentChunks(Long orgId, List<RetrievedChunk> matchedChunks) {
        if (orgId == null) throw new IllegalArgumentException("orgId is required for retrieval");
        if (matchedChunks.isEmpty()) return List.of();

        Set<Long> documentIds = new HashSet<>();
        Map<Long, Double> scoreByDocument = new HashMap<>();
        LinkedHashMap<String, RetrievedChunk> results = new LinkedHashMap<>();
        for (RetrievedChunk chunk : matchedChunks) {
            documentIds.add(chunk.docId());
            scoreByDocument.merge(chunk.docId(), chunk.score(), Math::max);
            results.putIfAbsent(chunkKey(chunk), chunk);
        }

        vectorIndexes.getOrDefault(orgId, List.of()).stream()
                .map(IndexEntry::chunk)
                .filter(chunk -> documentIds.contains(chunk.docId()))
                .sorted(Comparator.comparingInt(RetrievedChunk::page)
                        .thenComparingInt(RetrievedChunk::chunkIndex))
                .forEach(chunk -> results.putIfAbsent(chunkKey(chunk),
                        chunk.withScore(scoreByDocument.get(chunk.docId()))));
        return List.copyOf(results.values());
    }

    public RelevanceSignals inspectRelevance(Long orgId, String question) {
        if (orgId == null) throw new IllegalArgumentException("orgId is required for retrieval");
        Set<String> queryTerms = meaningfulTokens(question);
        if (queryTerms.isEmpty()) return new RelevanceSignals(0.0, 0.0, false);

        float[] query = embeddings.embed(question);
        return vectorIndexes.getOrDefault(orgId, List.of()).stream()
                .map(entry -> {
                    double similarity = EmbeddingClient.cosine(query, entry.vector());
                    return relevanceSignals(queryTerms, entry, similarity);
                })
                .max(Comparator.comparingDouble(signal ->
                        Math.max(signal.salientTermCoverage(), signal.embeddingSimilarity())))
                .orElse(new RelevanceSignals(0.0, 0.0, false));
    }

    private RelevanceSignals relevanceSignals(Set<String> queryTerms, IndexEntry entry, double vectorScore) {
        long matchingTerms = meaningfulTokens(entry.chunk().text()).stream().filter(queryTerms::contains).count();
        double coverage = (double) matchingTerms / queryTerms.size();
        return new RelevanceSignals(coverage, vectorScore,
                coverage >= relevanceThreshold || vectorScore >= relevanceThreshold);
    }

    private String chunkKey(RetrievedChunk chunk) {
        return chunk.docId() + ":" + chunk.page() + ":" + chunk.chunkIndex();
    }

    private double bm25Score(String question, String text) {
        Set<String> terms = meaningfulTokens(question);
        double score = 0;
        for (String word : meaningfulTokens(text)) if (terms.contains(word)) score += 1.0;
        return score;
    }

    private Set<String> meaningfulTokens(String text) {
        Set<String> tokens = new HashSet<>();
        for (String token : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (token.length() > 2 && !STOP_WORDS.contains(token)) tokens.add(token);
        }
        return tokens;
    }

    private int rank(List<ScoredEntry> entries, ScoredEntry target, boolean lexical) {
        double targetScore = lexical ? target.lexicalScore() : target.vectorScore();
        int rank = 1;
        for (ScoredEntry entry : entries) {
            double score = lexical ? entry.lexicalScore() : entry.vectorScore();
            if (score > targetScore) rank++;
        }
        return rank;
    }
}
