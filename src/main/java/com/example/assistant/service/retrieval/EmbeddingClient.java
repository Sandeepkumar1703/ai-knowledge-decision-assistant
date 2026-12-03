package com.example.assistant.service.retrieval;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
public class EmbeddingClient {
    public float[] embed(String text) {
        float[] vector = new float[128];
        for (String token : text.toLowerCase(Locale.ROOT).split("\\s+")) {
            int hash = Arrays.hashCode(token.getBytes(StandardCharsets.UTF_8)) & Integer.MAX_VALUE;
            vector[hash % vector.length] += 1.0f;
        }
        float norm = 0;
        for (float value : vector) norm += value * value;
        norm = (float) Math.sqrt(Math.max(norm, 1.0f));
        for (int i = 0; i < vector.length; i++) vector[i] /= norm;
        return vector;
    }

    public static double cosine(float[] left, float[] right) {
        double dot = 0;
        for (int i = 0; i < left.length && i < right.length; i++) dot += left[i] * right[i];
        return dot;
    }
}
