package com.example.assistant.repository;

import com.example.assistant.domain.Assistant;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface AssistantRepository extends JpaRepository<Assistant, Long> {
    Optional<Assistant> findByOrgId(Long orgId);
    Optional<Assistant> findByPublicTokenAndActiveTrue(String publicToken);
}
