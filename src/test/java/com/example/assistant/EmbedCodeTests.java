package com.example.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class EmbedCodeTests {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    @Test
    void endpointDashboardAndScriptUseTheSameResponsiveIframeMarkup() throws Exception {
        String registration = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orgName\":\"Embed & Test\",\"email\":\"embed-test@example.org\","
                                + "\"password\":\"password123\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String adminToken = mapper.readTree(registration).get("accessToken").asText();

        JsonNode code = mapper.readTree(mvc.perform(get("/api/assistant/embed-code")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        String assistantToken = mvc.perform(get("/api/assistant")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String publicToken = mapper.readTree(assistantToken).get("publicToken").asText();
        String expected = "<iframe src=\"http://localhost/a/" + publicToken
                + "\" title=\"AI Assistant\" style=\"border:0;width:100%;max-width:480px;"
                + "height:min(600px,80vh);min-height:360px;\"></iframe>";
        String expectedFullWidth = "<iframe src=\"http://localhost/a/" + publicToken
                + "\" title=\"AI Assistant\" style=\"border:0;width:100%;"
                + "height:min(700px,85vh);min-height:360px;\"></iframe>";

        assertEquals(expected, code.get("iframe").asText());
        assertEquals(expectedFullWidth, code.get("fullWidthIframe").asText());
        Matcher encoded = Pattern.compile("data-iframe=\"([A-Za-z0-9+/=]+)\"")
                .matcher(code.get("script").asText());
        org.junit.jupiter.api.Assertions.assertTrue(encoded.find());
        assertEquals(expected, new String(Base64.getDecoder().decode(encoded.group(1)), StandardCharsets.UTF_8));
        Matcher fullWidthEncoded = Pattern.compile("data-iframe=\"([A-Za-z0-9+/=]+)\"")
                .matcher(code.get("fullWidthScript").asText());
        org.junit.jupiter.api.Assertions.assertTrue(fullWidthEncoded.find());
        assertEquals(expectedFullWidth, new String(
                Base64.getDecoder().decode(fullWidthEncoded.group(1)), StandardCharsets.UTF_8));

        String script = mvc.perform(get("/embed.js")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        org.junit.jupiter.api.Assertions.assertTrue(script.contains("dataset.iframe"));
        org.junit.jupiter.api.Assertions.assertTrue(script.contains("dataset.layout"));
        org.junit.jupiter.api.Assertions.assertTrue(script.contains("assistantLayout"));
        org.junit.jupiter.api.Assertions.assertTrue(script.contains("document.importNode"));

        String chatPage = mvc.perform(get("/a/{token}", publicToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        org.junit.jupiter.api.Assertions.assertTrue(chatPage.contains(
                "data-organization-name=\"Embed &amp; Test\""));
        org.junit.jupiter.api.Assertions.assertTrue(chatPage.contains(
                "chatHeader.textContent=organizationName&&organizationName.trim()?organizationName:'Assistant'"));

        String standaloneChatPage = mvc.perform(get("/chat.html"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        org.junit.jupiter.api.Assertions.assertTrue(standaloneChatPage.contains("data-organization-name=\"\""));
    }

    @Test
    void sharedIframeTemplateHasTheCanonicalResponsiveAttributes() throws Exception {
        String template = mvc.perform(get("/iframe-template.html")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString().trim();

        assertEquals("<iframe src=\"{{src}}\" title=\"AI Assistant\" style=\"{{style}}\"></iframe>",
                template);
    }

    @Test
    void dashboardAuthMarkupKeepsRequiredControlsWithoutRemovedHelpCopy() throws Exception {
        String appScript = mvc.perform(get("/app.js")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertTrue(appScript.contains("for=\"orgName\""));
        assertTrue(appScript.contains("placeholder=\"Enter your organization name\""));
        assertTrue(appScript.contains("autocomplete=\"organization\""));
        assertTrue(appScript.contains("for=\"email\""));
        assertTrue(appScript.contains("placeholder=\"name@organization.com\""));
        assertTrue(appScript.contains("autocomplete=\"email\""));
        assertTrue(appScript.contains("for=\"password\""));
        assertTrue(appScript.contains("current-password"));
        assertTrue(appScript.contains("new-password"));
        assertTrue(appScript.contains("Copy URL"));
        assertTrue(appScript.contains("Regenerate token"));
        assertTrue(appScript.contains("Full width iframe embed code"));
        assertTrue(appScript.contains("Copy embed code"));
        assertFalse(appScript.contains("How to use"));
        assertFalse(appScript.contains("If you regenerate the token, update this code on your website."));
        assertFalse(appScript.contains("Or share the assistant URL directly:"));
    }
}
