package com.example.assistant.service.decision;

import com.example.assistant.service.policy.PolicyRule;
import com.example.assistant.service.retrieval.RetrievedChunk;
import org.springframework.stereotype.Component;

import java.util.*;

@Component
public class ChoiceDecision implements Decision<String> {
    public static final double POLICY_SCORE_MARGIN = 0.05;

    @Override
    public DecisionResult<String> decide(DecisionInput in) {
        if (in.chunks().isEmpty()) return new DecisionResult<>("choice", null, 0.0, "No policy document found");
        Set<String> terms = tokens(in.question());
        RetrievedChunk selected = in.chunks().stream()
                .max(Comparator.comparingInt((RetrievedChunk chunk) ->
                                overlap(terms, tokens(chunk.filename() + " " + chunk.text())))
                        .thenComparingDouble(RetrievedChunk::score))
                .orElseThrow();
        return new DecisionResult<>("choice", selected.filename(), 0.95,
                selected.filename() + " — Page " + selected.page());
    }

    public DecisionResult<String> selectPolicy(String question, List<PolicyRule> rules, List<RetrievedChunk> chunks) {
        List<String> selectedDocuments = selectPolicyDocuments(rules, chunks);
        if (selectedDocuments.isEmpty()) {
            return new DecisionResult<>("choice", null, 0.0, "No applicable policy rule set found");
        }
        String selected = selectedDocuments.get(0);
        RetrievedChunk source = chunks.stream().filter(chunk -> chunk.filename().equals(selected))
                .max(Comparator.comparingDouble(RetrievedChunk::score)).orElseThrow();
        String evidence = selectedDocuments.stream().map(document -> chunks.stream()
                        .filter(chunk -> chunk.filename().equals(document))
                        .max(Comparator.comparingDouble(RetrievedChunk::score))
                        .map(chunk -> chunk.filename() + " — Page " + chunk.page())
                        .orElse(document))
                .collect(java.util.stream.Collectors.joining(", "));
        return new DecisionResult<>("choice", selected, 0.95, evidence);
    }

    public List<String> selectPolicyDocuments(List<PolicyRule> rules, List<RetrievedChunk> chunks) {
        if (rules.isEmpty() || chunks.isEmpty()) return List.of();

        Map<String, Double> documentScores = new HashMap<>();
        for (PolicyRule rule : rules) {
            double score = chunks.stream()
                    .filter(chunk -> chunk.filename().equals(rule.sourceDoc()))
                    .mapToDouble(RetrievedChunk::score)
                    .max().orElse(-1.0);
            if (score >= 0.0) documentScores.merge(rule.sourceDoc(), score, Math::max);
        }
        if (documentScores.isEmpty()) return List.of();

        double topScore = documentScores.values().stream().mapToDouble(Double::doubleValue).max().orElse(0.0);
        return documentScores.entrySet().stream()
                .filter(entry -> topScore - entry.getValue() <= POLICY_SCORE_MARGIN)
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed().thenComparing(Map.Entry::getKey))
                .map(Map.Entry::getKey)
                .toList();
    }

    private int overlap(Set<String> left, Set<String> right) {
        int count = 0;
        for (String token : left) if (right.contains(token)) count++;
        return count;
    }

    private Set<String> tokens(String text) {
        Set<String> result = new HashSet<>();
        for (String token : text.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (token.length() > 2) result.add(token);
        }
        return result;
    }
}
