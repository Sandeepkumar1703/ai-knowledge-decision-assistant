package com.example.assistant.service.llm;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class AnthropicAndExtractiveLlmClient implements LlmClient {
    private final String apiKey;
    private final String model;
    private final ObjectMapper mapper;

    public AnthropicAndExtractiveLlmClient(@Value("${app.anthropic.api-key:}") String apiKey,
                                           @Value("${app.anthropic.model:claude-3-5-haiku-latest}") String model,
                                           ObjectMapper mapper) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.model = model; this.mapper = mapper;
    }

    @Override public boolean isAvailable() { return !apiKey.isBlank(); }

    @Override
    public String generate(String systemPrompt, String context, String question) {
        if (!isAvailable()) return "EXTRACTIVE MODE: " + context;
        try {
            var body = mapper.createObjectNode();
            body.put("model", model).put("max_tokens", 700).put("temperature", 0);
            var messages = body.putArray("messages");
            messages.add(mapper.createObjectNode().put("role", "user")
                    .put("content", systemPrompt + "\nContext:\n" + context + "\nQuestion:\n" + question));
            HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.anthropic.com/v1/messages"))
                    .header("x-api-key", apiKey).header("anthropic-version", "2023-06-01")
                    .header("content-type", "application/json").POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body))).build();
            HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 400) throw new IllegalStateException("Anthropic API failure " + response.statusCode());
            var json = mapper.readTree(response.body());
            return json.path("content").isArray() && !json.path("content").isEmpty()
                    ? json.path("content").get(0).path("text").asText()
                    : "The knowledge base could not produce a complete answer.";
        } catch (Exception ex) {
            return "EXTRACTIVE MODE: " + context;
        }
    }
}
