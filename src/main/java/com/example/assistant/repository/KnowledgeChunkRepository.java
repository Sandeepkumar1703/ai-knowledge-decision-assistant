package com.example.assistant.repository;

import com.example.assistant.domain.KnowledgeChunk;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface KnowledgeChunkRepository extends JpaRepository<KnowledgeChunk, Long> {
    List<KnowledgeChunk> findAllByOrderByIdAsc();
    void deleteByOrgIdAndDocumentId(Long orgId, Long documentId);
}
