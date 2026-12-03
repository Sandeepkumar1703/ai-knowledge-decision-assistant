package com.example.assistant.service.decision;

import com.example.assistant.service.retrieval.RetrievedChunk;
import java.util.List;

public record DecisionInput(String question, List<RetrievedChunk> chunks, String conditionId,
                            String operator, Double threshold, Object userFact) {}
