package com.example.assistant.service.llm;

public interface LlmClient {
    String generate(String systemPrompt, String context, String question);
    boolean isAvailable();
}
