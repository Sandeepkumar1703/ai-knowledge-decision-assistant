package com.example.assistant.repository;

import com.example.assistant.domain.KnowledgeChunk;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

public interface KnowledgeChunkRepository extends JpaRepository<KnowledgeChunk, Long> {
    List<KnowledgeChunk> findAllByOrderByIdAsc();

    @Modifying
    @Transactional
    @Query("delete from KnowledgeChunk chunk where chunk.orgId = :orgId and chunk.documentId = :documentId")
    int deleteByOrgIdAndDocumentId(@Param("orgId") Long orgId, @Param("documentId") Long documentId);
}
