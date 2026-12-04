package com.example.assistant;

import com.example.assistant.domain.KnowledgeChunk;
import com.example.assistant.domain.Organization;
import com.example.assistant.repository.KnowledgeChunkRepository;
import com.example.assistant.repository.OrganizationRepository;
import com.example.assistant.service.retrieval.RetrievalService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class RetrievalPersistenceTests {
    @Autowired KnowledgeChunkRepository chunks;
    @Autowired OrganizationRepository organizations;
    @Autowired RetrievalService retrieval;

    @Test
    void rebuildIndexLoadsPersistedChunksForTheirTenant() {
        Organization org = organizations.save(new Organization("Restart Index Test"));
        chunks.save(new KnowledgeChunk(org.getId(), 88001L, "CarePlus_Leave.pdf", 2, 0,
                "Employees receive twelve weeks of medical leave after submitting provider details."));

        retrieval.rebuildIndex();
        var result = retrieval.retrieve(org.getId(), "medical leave weeks", 5);

        assertFalse(result.isEmpty());
        assertTrue(result.stream().allMatch(chunk -> chunk.orgId().equals(org.getId())));
        assertTrue(result.stream().anyMatch(chunk -> chunk.filename().equals("CarePlus_Leave.pdf")
                && chunk.page() == 2));
    }
}
