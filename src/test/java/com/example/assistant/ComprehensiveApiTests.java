package com.example.assistant;

import com.example.assistant.domain.Document;
import com.example.assistant.repository.AssistantRepository;
import com.example.assistant.repository.DocumentRepository;
import com.example.assistant.service.retrieval.RetrievalService;
import com.example.assistant.service.retrieval.RetrievedChunk;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

import java.io.ByteArrayOutputStream;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class ComprehensiveApiTests {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired DocumentRepository documents;
    @Autowired AssistantRepository assistants;
    @Autowired RetrievalService retrieval;

    @Test
    void crossOrgDocumentApiIsolation() throws Exception {
        String tokenA = register("Northfield API", "north-api@example.org");
        String tokenB = register("CarePlus API", "care-api@example.org");

        String upload = mvc.perform(multipart("/api/documents")
                        .file(new MockMultipartFile("file", "Northfield.pdf", "application/pdf", pdfBytes(1)))
                        .header("Authorization", "Bearer " + tokenA))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long documentId = mapper.readTree(upload).get("id").asLong();

        mvc.perform(get("/api/documents/{id}", documentId).header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/documents/{id}", documentId).header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isNotFound());
    }

    @Test
    void askRejectsAdminInvalidTokenAndEmptyQuestionAndRejectsAssistantOnDocuments() throws Exception {
        String adminToken = register("Ask Security", "ask-security@example.org");
        String assistantToken = getAssistantToken(adminToken);

        mvc.perform(post("/api/ask").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + assistantToken + "\",\"question\":\"GPA requirement\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail", containsString("Admin JWT")));

        mvc.perform(post("/api/ask").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"not-a-real-token\",\"question\":\"GPA requirement\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail", containsString("Invalid or inactive assistant token")));

        mvc.perform(post("/api/ask").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + assistantToken + "\",\"question\":\"  \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail", containsString("Question cannot be empty")));

        mvc.perform(get("/api/documents").header("Authorization", "Bearer " + assistantToken))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/assistant").header("Authorization", "Bearer " + assistantToken))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/usage").header("Authorization", "Bearer " + assistantToken))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/org/me").header("Authorization", "Bearer " + assistantToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void regeneratedTokenInvalidatesOldAndNewTokenWorks() throws Exception {
        String adminToken = register("Token Regen", "regen@example.org");
        String oldToken = getAssistantToken(adminToken);

        String body = mvc.perform(post("/api/assistant/regenerate")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String newToken = mapper.readTree(body).get("publicToken").asText();
        assertNotEquals(oldToken, newToken);

        mvc.perform(post("/api/ask").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + oldToken + "\",\"question\":\"GPA requirement\"}"))
                .andExpect(status().isUnauthorized());

        mvc.perform(post("/api/ask").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + newToken + "\",\"question\":\"GPA requirement\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").exists());
    }

    @Test
    void orgAAskAboutOrgBPdfReturnsNoSources() throws Exception {
        String tokenA = register("Ask Northfield", "ask-north@example.org");
        String tokenB = register("Ask CarePlus", "ask-care@example.org");
        String assistantA = getAssistantToken(tokenA);
        String assistantB = getAssistantToken(tokenB);

        Long northfieldOrgId = orgIdFromAssistant(assistantA);
        Document northDoc = documents.save(new Document(northfieldOrgId, "Scholarship_Rules.pdf", 100));
        retrieval.indexChunk(new RetrievedChunk(northfieldOrgId, northDoc.getId(), "Scholarship_Rules.pdf",
                1, 0, "Merit Scholarship applicants must have a GPA of at least 8.0 and be in year 1 to 4.", 0));
        Document careDoc = documents.save(new Document(orgIdFromAssistant(assistantB), "Claims_Procedure.pdf", 100));
        careDoc.setPageCount(2); careDoc.setStatus(Document.Status.READY); documents.save(careDoc);
        retrieval.indexChunk(new RetrievedChunk(orgIdFromAssistant(assistantB), careDoc.getId(),
                "Claims_Procedure.pdf", 2, 0,
                "Claims require member ID, provider ID, service date, amount, and submission within 180 days.", 0));

        mvc.perform(post("/api/ask").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + assistantA + "\",\"question\":\"What documents and identifiers are required to submit a CarePlus claim?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer", containsString("knowledge base does not contain")))
                .andExpect(jsonPath("$.references", hasSize(0)))
                .andExpect(jsonPath("$.answered").value(false));
    }

    @Test
    void uploadLimitPdfPageSizeAndRenamedTextErrors() throws Exception {
        String tokenCount = register("Count Limits", "count-limits@example.org");
        for (int i = 0; i < 10; i++) {
            mvc.perform(multipart("/api/documents")
                            .file(new MockMultipartFile("file", "doc" + i + ".pdf", "application/pdf", pdfBytes(1)))
                            .header("Authorization", "Bearer " + tokenCount))
                    .andExpect(status().isCreated());
        }
        mvc.perform(multipart("/api/documents")
                        .file(new MockMultipartFile("file", "eleventh.pdf", "application/pdf", pdfBytes(1)))
                        .header("Authorization", "Bearer " + tokenCount))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail", containsString("10 PDFs")));

        String tokenPages = register("Page Limits", "page-limits@example.org");
        mvc.perform(multipart("/api/documents")
                        .file(new MockMultipartFile("file", "twentyone.pdf", "application/pdf", pdfBytes(21)))
                        .header("Authorization", "Bearer " + tokenPages))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail", containsString("20 page")));

        String tokenSize = register("Size Limits", "size-limits@example.org");
        byte[] oversized = new byte[(10 * 1024 * 1024) + 1];
        mvc.perform(multipart("/api/documents")
                        .file(new MockMultipartFile("file", "oversized.pdf", "application/pdf", oversized))
                        .header("Authorization", "Bearer " + tokenSize))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.detail", containsString("10 MB")));

        String tokenText = register("Text Limits", "text-limits@example.org");
        mvc.perform(multipart("/api/documents")
                        .file(new MockMultipartFile("file", "renamed.pdf", "application/pdf", "plain text".getBytes()))
                        .header("Authorization", "Bearer " + tokenText))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.detail", containsString("Invalid or corrupt PDF")));
    }

    @Test
    void encryptedPdfReturnsSpecificPasswordProtectionError() throws Exception {
        String adminToken = register("Encrypted PDF", "encrypted-pdf@example.org");
        byte[] encrypted = encryptedPdfBytes();

        mvc.perform(multipart("/api/documents")
                        .file(new MockMultipartFile("file", "encrypted.pdf", "application/pdf", encrypted))
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail", containsString("Password-protected PDFs are not supported")));
    }

    @Test
    void scholarshipDecisionReturnsThreeSystem1TypesAndStableVerdictWithoutApiKey() throws Exception {
        String token = register("Scholarship Decisions", "decisions@example.org");
        String assistant = getAssistantToken(token);
        orgIdFromAssistant(assistant);
        JsonNode assistantJson = mapper.readTree(mvc.perform(get("/api/assistant")
                        .header("Authorization", "Bearer " + token)).andReturn().getResponse().getContentAsString());
        Long orgId = orgIdFromAssistant(assistantJson.get("publicToken").asText());

        retrieval.indexChunk(new RetrievedChunk(orgId, 9001L, "Scholarship_Rules.pdf", 4, 0,
                "Merit scholarship applicants must have GPA at least 8.0 and be in year 1 to 4. A conflicting full sports scholarship disqualifies the applicant.", 0));

        String question = "I'm a 2nd year student with GPA 8.2 and a sports scholarship, am I eligible for the merit scholarship?";
        String first = mvc.perform(post("/api/ask").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + assistant + "\",\"question\":\"" + question + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.decisions").isArray())
                .andExpect(jsonPath("$.decisions[*].type", hasItems("boolean:gpa", "boolean:year", "choice", "score")))
                .andExpect(jsonPath("$.verdict").exists()).andExpect(jsonPath("$.mode").value("extractive"))
                .andReturn().getResponse().getContentAsString();

        String second = mvc.perform(post("/api/ask").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + assistant + "\",\"question\":\"" + question + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertEquals(mapper.readTree(first).get("verdict").asText(), mapper.readTree(second).get("verdict").asText());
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

    private Long orgIdFromAssistant(String token) {
        return assistants.findByPublicTokenAndActiveTrue(token)
                .orElseThrow(() -> new IllegalArgumentException("Assistant token not found"))
                .getOrgId();
    }

    private byte[] pdfBytes(int pages) throws Exception {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (int pageNumber = 1; pageNumber <= pages; pageNumber++) {
                PDPage page = new PDPage(); document.addPage(page);
                try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
                    stream.beginText(); stream.setFont(font, 12); stream.newLineAtOffset(72, 720);
                    stream.showText("Knowledge base test policy page " + pageNumber); stream.endText();
                }
            }
            document.save(out);
            return out.toByteArray();
        }
    }

    private byte[] encryptedPdfBytes() throws Exception {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            document.addPage(new PDPage());
            StandardProtectionPolicy policy = new StandardProtectionPolicy(
                    "owner-password", "user-password", new AccessPermission());
            policy.setEncryptionKeyLength(128);
            document.protect(policy);
            document.save(out);
            return out.toByteArray();
        }
    }
}
