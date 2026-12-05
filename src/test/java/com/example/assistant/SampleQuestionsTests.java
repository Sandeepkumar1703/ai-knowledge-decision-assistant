package com.example.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class SampleQuestionsTests {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    @Test
    void sampleQuestionsRunAndOutOfScopeQueriesAreRejected() throws Exception {
        JsonNode sampleQuestions = mapper.readTree(Path.of("sample_data", "test_questions.json").toFile());
        Map<String, Integer> expectedQuestionCounts = Map.of("greenfield", 16, "metrocare", 12);
        assertEquals(expectedQuestionCounts.size(), sampleQuestions.size(), "sample organization count");
        for (var expected : expectedQuestionCounts.entrySet()) {
            assertTrue(sampleQuestions.has(expected.getKey()), "missing sample organization " + expected.getKey());
            assertEquals(expected.getValue(), sampleQuestions.path(expected.getKey()).size(),
                    expected.getKey() + " question count");
        }

        var organizations = sampleQuestions.fields();
        while (organizations.hasNext()) {
            var organization = organizations.next();
            String adminToken = register(organization.getKey());
            String assistantToken = assistantToken(adminToken);
            uploadSamplePdfs(organization.getKey(), adminToken);

            for (JsonNode sample : organization.getValue()) {
                String question = sample.path("question").asText();
                JsonNode request = mapper.createObjectNode()
                        .put("token", assistantToken)
                        .put("question", question);
                String responseBody = mvc.perform(post("/api/ask")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(mapper.writeValueAsBytes(request)))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString();
                JsonNode response = mapper.readTree(responseBody);
                assertTrue(response.hasNonNull("answer"), organization.getKey() + ": " + question);
                if (sample.path("type").asText().equals("out_of_scope")) {
                    assertTrue(response.path("answer").asText()
                                    .contains("knowledge base does not contain"),
                            organization.getKey() + ": " + question);
                }
            }
        }
    }

    private void uploadSamplePdfs(String organization, String adminToken) throws Exception {
        Path directory = Path.of("sample_data", organization);
        try (var files = Files.list(directory)) {
            for (Path pdf : files.filter(path -> path.getFileName().toString().endsWith(".pdf")).sorted().toList()) {
                MockMultipartFile file = new MockMultipartFile("file", pdf.getFileName().toString(),
                        "application/pdf", Files.readAllBytes(pdf));
                mvc.perform(multipart("/api/documents")
                                .file(file)
                                .header("Authorization", "Bearer " + adminToken))
                        .andExpect(status().isCreated());
            }
        }
    }

    private String register(String organization) throws Exception {
        String email = organization + "-" + UUID.randomUUID() + "@example.org";
        String request = mapper.createObjectNode()
                .put("orgName", organization)
                .put("email", email)
                .put("password", "password123")
                .toString();
        String body = mvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(body).path("accessToken").asText();
    }

    private String assistantToken(String adminToken) throws Exception {
        String body = mvc.perform(get("/api/assistant")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(body).path("publicToken").asText();
    }
}
