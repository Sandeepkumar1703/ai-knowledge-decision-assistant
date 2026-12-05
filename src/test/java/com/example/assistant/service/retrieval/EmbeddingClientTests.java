package com.example.assistant.service.retrieval;

import dev.langchain4j.model.embedding.EmbeddingModel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class EmbeddingClientTests {
    @Test
    void langchain4jModeValidatesTheModelAtStartup() {
        EmbeddingModel model = mock(EmbeddingModel.class);

        new EmbeddingClient("langchain4j", () -> model);

        verify(model).embed("embedding model startup validation");
    }

    @Test
    void modelLoadFailureFallsBackToHashedEmbeddings() {
        EmbeddingClient client = new EmbeddingClient("langchain4j", () -> {
            throw new IllegalStateException("model unavailable");
        });

        assertEquals(128, client.embed("fallback vector").length);
    }

    @Test
    void unsupportedModeFailsClearly() {
        assertThrows(IllegalArgumentException.class,
                () -> new EmbeddingClient("unknown", () -> null));
    }
}
