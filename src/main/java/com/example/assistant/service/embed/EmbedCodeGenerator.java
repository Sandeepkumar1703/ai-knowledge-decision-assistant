package com.example.assistant.service.embed;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

@Component
public class EmbedCodeGenerator {
    private static final String SOURCE_PLACEHOLDER = "{{src}}";
    private final String iframeTemplate;

    public EmbedCodeGenerator() {
        try (InputStream input = EmbedCodeGenerator.class.getResourceAsStream("/static/iframe-template.html")) {
            if (input == null) throw new IllegalStateException("Shared iframe template is missing");
            iframeTemplate = new String(input.readAllBytes(), StandardCharsets.UTF_8).trim();
        } catch (IOException exception) {
            throw new IllegalStateException("Could not load shared iframe template", exception);
        }
        if (!iframeTemplate.contains(SOURCE_PLACEHOLDER)) {
            throw new IllegalStateException("Shared iframe template has no source placeholder");
        }
    }

    public Map<String, String> generate(String origin, String token) {
        String assistantUrl = origin + "/a/" + token;
        String iframe = iframeTemplate.replace(SOURCE_PLACEHOLDER, escapeAttribute(assistantUrl));
        String encodedIframe = Base64.getEncoder().encodeToString(iframe.getBytes(StandardCharsets.UTF_8));
        String script = "<script src=\"" + escapeAttribute(origin + "/embed.js")
                + "\" data-token=\"" + escapeAttribute(token)
                + "\" data-iframe=\"" + encodedIframe + "\"></script>";
        return Map.of("iframe", iframe, "script", script);
    }

    private String escapeAttribute(String value) {
        return value.replace("&", "&amp;").replace("\"", "&quot;")
                .replace("<", "&lt;").replace(">", "&gt;");
    }
}
