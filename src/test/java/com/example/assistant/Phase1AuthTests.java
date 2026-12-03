package com.example.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class Phase1AuthTests {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    @BeforeEach
    void clean() {}

    @Test
    void registerLoginOrgAndAssistant() throws Exception {
        String token = register("Northfield University", "admin@northfield.example");

        mvc.perform(get("/api/org/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Northfield University"));
        mvc.perform(get("/api/assistant").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.publicToken").isNotEmpty());

        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"admin@northfield.example\",\"password\":\"password123\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accessToken").isNotEmpty());
    }

    @Test
    void assistantTokenRejectedAndRegenerationInvalidatesOld() throws Exception {
        String adminToken = register("Northfield", "one@northfield.example");
        String oldToken = getAssistantToken(adminToken);

        mvc.perform(get("/api/org/me").header("Authorization", "Bearer " + oldToken))
                .andExpect(status().isUnauthorized());

        String body = mvc.perform(post("/api/assistant/regenerate")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode json = mapper.readTree(body);
        assertNotEquals(oldToken, json.get("publicToken").asText());
    }

    @Test
    void twoOrganizationsRemainSeparate() throws Exception {
        String tokenA = register("Northfield", "a@northfield.example");
        String tokenB = register("CarePlus", "b@careplus.example");

        String orgA = mvc.perform(get("/api/org/me").header("Authorization", "Bearer " + tokenA))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String orgB = mvc.perform(get("/api/org/me").header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertEquals("Northfield", mapper.readTree(orgA).get("name").asText());
        assertEquals("CarePlus", mapper.readTree(orgB).get("name").asText());
        assertNotEquals(getAssistantToken(tokenA), getAssistantToken(tokenB));
    }

    private String register(String orgName, String email) throws Exception {
        String body = "{\"orgName\":\"" + orgName + "\",\"email\":\"" + email
                + "\",\"password\":\"password123\"}";
        String response = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(response).get("accessToken").asText();
    }

    private String getAssistantToken(String adminToken) throws Exception {
        String response = mvc.perform(get("/api/assistant")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(response).get("publicToken").asText();
    }
}
