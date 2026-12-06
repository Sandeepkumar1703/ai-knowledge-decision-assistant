package com.example.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.assistant.repository.AssistantRepository;
import com.example.assistant.service.retrieval.RetrievalService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class SampleQuestionsTests {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired AssistantRepository assistants;
    @Autowired RetrievalService retrieval;

    private static final Map<String, String> EXPECTED_VERDICTS = Map.of(
            "I am a second-year student with a GPA of 8.2 and I already have a full sports scholarship. "
                    + "Am I eligible for the Merit Scholarship?", "NOT_ELIGIBLE",
            "I am a third-year student with a GPA of 7.2 and I do not have a sports scholarship. "
                    + "Am I eligible for the Merit Scholarship?", "NOT_ELIGIBLE",
            "I am a second-year student with a GPA of 8.2. Am I eligible for the Merit Scholarship?",
            "NEEDS_REVIEW");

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
                if (shouldPrintSignals(question)) {
                    printRelevanceSignals(assistantToken, question);
                }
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
                assertExpectedVerdict(question, response, organization.getKey(), assistantToken);
                if (sample.path("type").asText().equals("out_of_scope")) {
                    assertTrue(response.path("answer").asText()
                                    .contains("knowledge base does not contain"),
                            organization.getKey() + ": " + question);
                    assertFalse(retrieval.inspectRelevance(
                            assistants.findByPublicTokenAndActiveTrue(assistantToken).orElseThrow().getOrgId(),
                            question).accepted(), organization.getKey() + ": " + question);
                }
            }

            List<String> extraOutOfScope = organization.getKey().equals("greenfield")
                    ? List.of("What is the cafeteria menu today?", "What is the cost of the bus pass?",
                            "Who is the vice chancellor?", "What is the hostel fee for Sundays?")
                    : List.of();
            for (String question : extraOutOfScope) {
                JsonNode response = ask(assistantToken, question);
                assertTrue(response.path("answer").asText().contains("knowledge base does not contain"),
                        organization.getKey() + ": " + question);
                assertFalse(retrieval.inspectRelevance(
                        assistants.findByPublicTokenAndActiveTrue(assistantToken).orElseThrow().getOrgId(), question)
                        .accepted(), organization.getKey() + ": " + question);
                printRelevanceSignals(assistantToken, question);
            }
        }
    }

    @Test
    void northfieldQuestionsUseTheOriginalKnowledgeBasePdf() throws Exception {
        List<NorthfieldQuestion> questions = List.of(
                new NorthfieldQuestion("QN2", "Can a first-year student apply for the Merit Scholarship?"),
                new NorthfieldQuestion("QN3", "How do I request a transcript?"),
                new NorthfieldQuestion("QN4", "What are the library timings?"),
                new NorthfieldQuestion("QN8", "I am a second-year student with a GPA of 8.2 and I do not have a sports scholarship. Am I eligible for the Merit Scholarship?"),
                new NorthfieldQuestion("QN10", "I am a fifth-year student with a GPA of 9.0 and I do not have a sports scholarship. Am I eligible for the Merit Scholarship?"),
                new NorthfieldQuestion("QN11", "I am a fourth-year student with a GPA of exactly 8.0 and I do not have a sports scholarship. Am I eligible for the Merit Scholarship?"),
                new NorthfieldQuestion("QN12", "I am a second-year student with a GPA of 8.2. Am I eligible for the Merit Scholarship?"));
        String adminToken = register("northfield");
        String assistantToken = assistantToken(adminToken);
        Path pdf = Path.of("sample_data", "demo", "Northfield_University_Sample_Knowledge_Base.pdf");
        MockMultipartFile file = new MockMultipartFile("file", pdf.getFileName().toString(),
                "application/pdf", Files.readAllBytes(pdf));
        mvc.perform(multipart("/api/documents")
                        .file(file)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isCreated());

        Long orgId = assistants.findByPublicTokenAndActiveTrue(assistantToken).orElseThrow().getOrgId();
        RetrievalService.RelevanceSignals fillerSignals = retrieval.inspectRelevance(orgId,
                "What is the minimum GPA required exactly?");
        assertTrue(fillerSignals.salientTermCoverage() >= 0.75);

        for (NorthfieldQuestion testCase : questions) {
            printRelevanceSignals(assistantToken, testCase.question());
            JsonNode response = ask(assistantToken, testCase.question());
            String answer = response.path("answer").asText();
            assertFalse(answer.isBlank(), testCase.id() + " returned an empty answer");
            System.out.printf("%s actual response: %s%n", testCase.id(), answer);
        }
    }

    private void assertExpectedVerdict(String question, JsonNode response, String organization,
                                       String assistantToken) {
        String expected = EXPECTED_VERDICTS.get(question);
        if (expected != null) {
            assertEquals(expected, response.path("verdict").asText(), organization + ": " + question);
            assertTrue(retrieval.inspectRelevance(
                    assistants.findByPublicTokenAndActiveTrue(assistantToken).orElseThrow().getOrgId(),
                    question).accepted(), organization + ": " + question);
        }
    }

    private JsonNode ask(String assistantToken, String question) throws Exception {
        JsonNode request = mapper.createObjectNode().put("token", assistantToken).put("question", question);
        String responseBody = mvc.perform(post("/api/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsBytes(request)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(responseBody);
    }

    private boolean shouldPrintSignals(String question) {
        return EXPECTED_VERDICTS.containsKey(question)
                || question.equals("How do I file a medical claim?")
                || question.equals("What is the minimum GPA for the Merit Scholarship?")
                || question.equals("What is the parking fee for staff?");
    }

    private void printRelevanceSignals(String assistantToken, String question) {
        Long orgId = assistants.findByPublicTokenAndActiveTrue(assistantToken).orElseThrow().getOrgId();
        RetrievalService.RelevanceSignals signals = retrieval.inspectRelevance(orgId, question);
        System.out.printf("Retrieval check: question=\"%s\" salientCoverage=%.3f embeddingSimilarity=%.3f result=%s%n",
                question, signals.salientTermCoverage(), signals.embeddingSimilarity(),
                signals.accepted() ? "ACCEPT" : "REJECT");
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

    private record NorthfieldQuestion(String id, String question) {}
}
