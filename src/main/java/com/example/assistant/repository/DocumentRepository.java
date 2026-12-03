package com.example.assistant.repository;

import com.example.assistant.domain.Document;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface DocumentRepository extends JpaRepository<Document, Long> {
    long countByOrgId(Long orgId);
    List<Document> findByOrgIdOrderByIdDesc(Long orgId);
    Optional<Document> findByIdAndOrgId(Long id, Long orgId);
}
