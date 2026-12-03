package com.example.assistant;

import com.example.assistant.domain.Document;
import com.example.assistant.repository.AssistantRepository;
import com.example.assistant.repository.DocumentRepository;
import com.example.assistant.repository.OrganizationRepository;
import com.example.assistant.service.retrieval.RetrievalService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class IsolationTests {
    @Autowired DocumentRepository documents;
    @Autowired OrganizationRepository organizations;
    @Autowired AssistantRepository assistants;
    @Autowired RetrievalService retrieval;

    @Test
    @Transactional
    void retrievalRequiresOrgIdAndNeverReturnsOtherTenantMetadata() {
        var northfield = organizations.save(new com.example.assistant.domain.Organization("Northfield"));
        var careplus = organizations.save(new com.example.assistant.domain.Organization("CarePlus"));
        var northDoc = documents.save(new Document(northfield.getId(), "Northfield.pdf", 100));
        northDoc.setStatus(Document.Status.READY); northDoc.setPageCount(1); documents.save(northDoc);
        var careDoc = documents.save(new Document(careplus.getId(), "CarePlus.pdf", 100));
        careDoc.setStatus(Document.Status.READY); careDoc.setPageCount(1); documents.save(careDoc);

        retrieval.indexChunk(new com.example.assistant.service.retrieval.RetrievedChunk(
                northfield.getId(), northDoc.getId(), "Northfield.pdf", 4, 0, "merit scholarship GPA requirement", 0));
        retrieval.indexChunk(new com.example.assistant.service.retrieval.RetrievedChunk(
                careplus.getId(), careDoc.getId(), "CarePlus.pdf", 2, 0, "medical leave claim procedure", 0));

        var careResults = retrieval.retrieve(careplus.getId(), "medical leave", 5);
        assertFalse(careResults.isEmpty());
        assertTrue(careResults.stream().allMatch(chunk -> chunk.orgId().equals(careplus.getId())));
        assertTrue(careResults.stream().noneMatch(chunk -> chunk.orgId().equals(northfield.getId())));

        var northfieldResults = retrieval.retrieve(northfield.getId(), "medical leave claim", 5);
        assertTrue(northfieldResults.isEmpty(), "Northfield must not retrieve CarePlus-only terms");

        var careOnlyResults = retrieval.retrieve(careplus.getId(), "astronomy scholarship merit GPA", 5);
        assertTrue(careOnlyResults.isEmpty(), "CarePlus must not retrieve Northfield-only terms");

        assertThrows(IllegalArgumentException.class, () -> retrieval.retrieve(null, "anything", 5));
    }
}
