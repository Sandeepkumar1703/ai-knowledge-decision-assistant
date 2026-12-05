package com.example.assistant;

import com.example.assistant.domain.Document;
import com.example.assistant.repository.DocumentRepository;
import com.example.assistant.repository.KnowledgeChunkRepository;
import com.example.assistant.service.retrieval.RetrievalService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class DocumentDeletionTests {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired DocumentRepository documents;
    @Autowired KnowledgeChunkRepository chunks;
    @Autowired RetrievalService retrieval;

    @Test
    void deletingUploadedDocumentRemovesItsChunksAndRetrievalEntries() throws Exception {
        String token = register("Delete chunks");
        long documentId = upload(token);
        Document document = documents.findById(documentId).orElseThrow();

        assertFalse(chunks.findAll().stream().filter(chunk -> chunk.getDocumentId().equals(documentId)).toList().isEmpty());
        assertFalse(retrieval.retrieve(document.getOrgId(), "knowledge base policy", 5).isEmpty());

        mvc.perform(delete("/api/documents/{id}", documentId).header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());

        assertFalse(documents.existsById(documentId));
        assertTrue(chunks.findAll().stream().noneMatch(chunk -> chunk.getOrgId().equals(document.getOrgId())
                && chunk.getDocumentId().equals(documentId)));
        assertTrue(retrieval.retrieve(document.getOrgId(), "knowledge base policy", 5).isEmpty());
    }

    @Test
    void deletingAnotherOrganizationsDocumentReturnsNotFoundAndKeepsIt() throws Exception {
        String ownerToken = register("Document owner");
        String otherToken = register("Different tenant");
        long documentId = upload(ownerToken);

        mvc.perform(delete("/api/documents/{id}", documentId).header("Authorization", "Bearer " + otherToken))
                .andExpect(status().isNotFound());

        assertTrue(documents.existsById(documentId));
        mvc.perform(delete("/api/documents/{id}", documentId).header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isNoContent());
    }

    @Test
    void deletingDocumentWithMissingPdfStillSucceeds() throws Exception {
        String token = register("Missing file");
        long documentId = upload(token);
        Document document = documents.findById(documentId).orElseThrow();
        Path storedPdf = Path.of("target", "test-uploads", document.getOrgId().toString(), documentId + ".pdf");
        assertTrue(Files.deleteIfExists(storedPdf));

        mvc.perform(delete("/api/documents/{id}", documentId).header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());

        assertFalse(documents.existsById(documentId));
    }

    private String register(String organization) throws Exception {
        String email = UUID.randomUUID() + "@example.org";
        String body = "{\"orgName\":\"" + organization + "\",\"email\":\"" + email
                + "\",\"password\":\"password123\"}";
        String response = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(response).get("accessToken").asText();
    }

    private long upload(String token) throws Exception {
        String response = mvc.perform(multipart("/api/documents")
                        .file(new MockMultipartFile("file", "deletion-test.pdf", "application/pdf", pdfBytes()))
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(response).get("id").asLong();
    }

    private byte[] pdfBytes() throws Exception {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
                stream.beginText();
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                stream.newLineAtOffset(72, 720);
                stream.showText("Knowledge base test policy for document deletion.");
                stream.endText();
            }
            document.save(out);
            return out.toByteArray();
        }
    }
}
