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
    private static final String STYLE_PLACEHOLDER = "{{style}}";
    private static final String CHAT_WIDGET_STYLE =
            "border:0;width:100%;max-width:480px;height:min(600px,80vh);min-height:360px;";
    private static final String FULL_WIDTH_STYLE =
            "border:0;width:100%;height:min(700px,85vh);min-height:360px;";
    private final String iframeTemplate;

    public EmbedCodeGenerator() {
        try (InputStream input = EmbedCodeGenerator.class.getResourceAsStream("/static/iframe-template.html")) {
            if (input == null) throw new IllegalStateException("Shared iframe template is missing");
            iframeTemplate = new String(input.readAllBytes(), StandardCharsets.UTF_8).trim();
        } catch (IOException exception) {
            throw new IllegalStateException("Could not load shared iframe template", exception);
        }
        if (!iframeTemplate.contains(SOURCE_PLACEHOLDER) || !iframeTemplate.contains(STYLE_PLACEHOLDER)) {
            throw new IllegalStateException("Shared iframe template is missing a required placeholder");
        }
    }

    public Map<String, String> generate(String origin, String token) {
        String assistantUrl = origin + "/a/" + token;
        String chatWidget = iframe(assistantUrl, CHAT_WIDGET_STYLE);
        String fullWidth = iframe(assistantUrl, FULL_WIDTH_STYLE);
        return Map.of(
                "iframe", chatWidget,
                "script", script(origin, token, chatWidget, "chat-widget"),
                "fullWidthIframe", fullWidth,
                "fullWidthScript", script(origin, token, fullWidth, "full-width"));
    }

    private String iframe(String assistantUrl, String style) {
        return iframeTemplate.replace(SOURCE_PLACEHOLDER, escapeAttribute(assistantUrl))
                .replace(STYLE_PLACEHOLDER, style);
    }

    private String script(String origin, String token, String iframe, String layout) {
        String encodedIframe = Base64.getEncoder().encodeToString(iframe.getBytes(StandardCharsets.UTF_8));
        return "<script src=\"" + escapeAttribute(origin + "/embed.js")
                + "\" data-token=\"" + escapeAttribute(token)
                + "\" data-layout=\"" + layout
                + "\" data-iframe=\"" + encodedIframe + "\"></script>";
    }

    private String escapeAttribute(String value) {
        return value.replace("&", "&amp;").replace("\"", "&quot;")
                .replace("<", "&lt;").replace(">", "&gt;");
    }
}
