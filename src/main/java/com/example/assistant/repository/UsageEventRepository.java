package com.example.assistant.repository;

import com.example.assistant.domain.UsageEvent;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UsageEventRepository extends JpaRepository<UsageEvent, Long> {
    long countByOrgIdAndEventType(Long orgId, String eventType);
}
