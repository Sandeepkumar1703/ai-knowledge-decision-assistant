package com.example.assistant.service.retrieval;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Supplier;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.embedding.onnx.allminilml6v2.AllMiniLmL6V2EmbeddingModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class EmbeddingClient {
    private static final Logger log = LoggerFactory.getLogger(EmbeddingClient.class);
    private final EmbeddingModel semanticModel;

    @Autowired
    public EmbeddingClient(@Value("${app.embeddings.mode:hashed}") String mode) {
        this(mode, AllMiniLmL6V2EmbeddingModel::new);
    }

    EmbeddingClient(String mode, Supplier<EmbeddingModel> semanticModelFactory) {
        this.semanticModel = switch (mode.trim().toLowerCase(Locale.ROOT)) {
            case "hashed" -> {
                log.info("Using hashed embeddings");
                yield null;
            }
            case "langchain4j", "all-minilm-l6-v2" -> loadSemanticModel(semanticModelFactory);
            default -> throw new IllegalArgumentException("Unsupported EMBEDDINGS_MODE: " + mode);
        };
    }

    private EmbeddingModel loadSemanticModel(Supplier<EmbeddingModel> semanticModelFactory) {
        try {
            EmbeddingModel model = Objects.requireNonNull(semanticModelFactory.get(),
                    "LangChain4j embedding model factory returned null");
            model.embed("embedding model startup validation");
            log.info("Using LangChain4j all-MiniLM-L6-v2 embeddings");
            return model;
        } catch (RuntimeException | LinkageError failure) {
            log.error("Could not load LangChain4j embeddings; falling back to hashed embeddings", failure);
            return null;
        }
    }

    public float[] embed(String text) {
        if (semanticModel != null) return semanticModel.embed(text).content().vector();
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
