package com.example.assistant;

import com.example.assistant.repository.AssistantRepository;
import com.example.assistant.service.decision.BooleanDecision;
import com.example.assistant.service.decision.Decomposition;
import com.example.assistant.service.policy.PolicyRule;
import com.example.assistant.service.retrieval.RetrievalService;
import com.example.assistant.service.retrieval.RetrievedChunk;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class DecisionFailureApiTests {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired AssistantRepository assistants;
    @Autowired RetrievalService retrieval;
    @MockBean BooleanDecision booleanDecision;

    @Test
    void decisionExceptionReturnsNeedsReviewWithHttp200() throws Exception {
        String adminToken = register("Decision Failure API", "decision-failure-api@example.org");
        String assistantJson = mvc.perform(get("/api/assistant").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String assistantToken = mapper.readTree(assistantJson).get("publicToken").asText();
        Long orgId = assistants.findByPublicTokenAndActiveTrue(assistantToken).orElseThrow().getOrgId();
        retrieval.indexChunk(new RetrievedChunk(orgId, 78001L, "Scholarship_Rules.pdf", 1, 0,
                "Merit Scholarship requires GPA at least 8.0 and excludes a conflicting full sports scholarship.", 0));
        when(booleanDecision.evaluate(any(PolicyRule.class), any(Decomposition.Fact.class)))
                .thenThrow(new IllegalStateException("Decision service failed"));

        JsonNode response = mapper.readTree(mvc.perform(post("/api/ask").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + assistantToken + "\",\"question\":\"I have GPA 8.4 and a sports scholarship, am I eligible for the merit scholarship?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verdict").value("NEEDS_REVIEW"))
                .andExpect(jsonPath("$.answered").value(false))
                .andExpect(jsonPath("$.answer", org.hamcrest.Matchers.containsString("human reviewer")))
                .andReturn().getResponse().getContentAsString());

        org.junit.jupiter.api.Assertions.assertEquals("NEEDS_REVIEW", response.get("verdict").asText());
    }

    private String register(String organization, String email) throws Exception {
        String request = "{\"orgName\":\"" + organization + "\",\"email\":\"" + email
                + "\",\"password\":\"password123\"}";
        String response = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(response).get("accessToken").asText();
    }
}
