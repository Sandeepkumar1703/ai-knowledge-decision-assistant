package com.example.assistant;

import com.example.assistant.domain.Document;
import com.example.assistant.domain.UsageEvent;
import com.example.assistant.repository.AssistantRepository;
import com.example.assistant.repository.DocumentRepository;
import com.example.assistant.repository.UsageEventRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class SecurityHardeningTests {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired ApplicationContext context;
    @Autowired AssistantRepository assistants;
    @Autowired DocumentRepository documents;
    @Autowired UsageEventRepository usage;

    @Test
    void noGeneratedSpringUserServiceIsConfigured() {
        assertTrue(context.getBeansOfType(org.springframework.security.core.userdetails.UserDetailsService.class)
                .isEmpty());
    }

    @Test
    void basicAuthorizationCannotAuthenticateAnAdminRequest() throws Exception {
        String basic = "Basic " + Base64.getEncoder().encodeToString("user:password".getBytes());
        mvc.perform(get("/api/org/me").header("Authorization", basic))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void publicRoutesRemainAvailableAndAdminApiRoutesRequireJwt() throws Exception {
        String adminToken = register("Public Routes", "public-routes@example.org");
        String assistantToken = assistantToken(adminToken);

        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"public-routes@example.org\",\"password\":\"password123\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/a/{token}", assistantToken)).andExpect(status().isOk());
        for (String asset : new String[]{"/chat.html", "/chat.css", "/styles.css", "/app.js"}) {
            mvc.perform(get(asset)).andExpect(status().isOk());
        }
        mvc.perform(post("/api/ask").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + assistantToken + "\",\"question\":\"What is covered?\"}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/org/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/documents")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/documents/999999")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/assistant")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/assistant/embed-code")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/assistant/regenerate")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/usage")).andExpect(status().isUnauthorized());

        mvc.perform(get("/api/org/me").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());
        mvc.perform(get("/api/documents").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());
        mvc.perform(get("/api/assistant").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());
        mvc.perform(get("/api/assistant/embed-code").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());
        mvc.perform(get("/api/usage").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());
    }

    @Test
    void assistantTokenCannotAccessAdminRoutesAndAdminJwtCannotAsk() throws Exception {
        String adminToken = register("Token Separation", "token-separation@example.org");
        String assistantToken = assistantToken(adminToken);

        mvc.perform(get("/api/documents").header("Authorization", "Bearer " + assistantToken))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/assistant").header("Authorization", "Bearer " + assistantToken))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/usage").header("Authorization", "Bearer " + assistantToken))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/ask").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + assistantToken + "\",\"question\":\"What is covered?\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void organizationCannotReadOtherOrganizationsUsageDocumentsOrAssistantSettings() throws Exception {
        String adminA = register("Tenant A", "tenant-a@example.org");
        String adminB = register("Tenant B", "tenant-b@example.org");
        String assistantA = assistantToken(adminA);
        String assistantB = assistantToken(adminB);
        Long orgA = assistants.findByPublicTokenAndActiveTrue(assistantA).orElseThrow().getOrgId();

        Document privateDocument = documents.save(new Document(orgA, "private-policy.pdf", 120));
        usage.save(new UsageEvent(orgA, "asked", "private question"));

        mvc.perform(get("/api/documents").header("Authorization", "Bearer " + adminB))
                .andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
        mvc.perform(get("/api/documents/{id}", privateDocument.getId())
                        .header("Authorization", "Bearer " + adminB))
                .andExpect(status().isNotFound());

        String usageA = mvc.perform(get("/api/usage").header("Authorization", "Bearer " + adminA))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String usageB = mvc.perform(get("/api/usage").header("Authorization", "Bearer " + adminB))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertEquals(1, mapper.readTree(usageA).get("asked").asInt());
        assertEquals(0, mapper.readTree(usageB).get("asked").asInt());

        JsonNode settingsA = mapper.readTree(mvc.perform(get("/api/assistant")
                        .header("Authorization", "Bearer " + adminA))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        JsonNode settingsB = mapper.readTree(mvc.perform(get("/api/assistant")
                        .header("Authorization", "Bearer " + adminB))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(assistantA, settingsA.get("publicToken").asText());
        assertEquals(assistantB, settingsB.get("publicToken").asText());
        assertNotEquals(settingsA.get("publicToken").asText(), settingsB.get("publicToken").asText());
    }

    private String register(String orgName, String email) throws Exception {
        String body = "{\"orgName\":\"" + orgName + "\",\"email\":\"" + email
                + "\",\"password\":\"password123\"}";
        String response = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(response).get("accessToken").asText();
    }

    private String assistantToken(String adminToken) throws Exception {
        String response = mvc.perform(get("/api/assistant").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(response).get("publicToken").asText();
    }
}
