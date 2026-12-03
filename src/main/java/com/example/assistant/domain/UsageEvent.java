package com.example.assistant.domain;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "usage_events")
public class UsageEvent {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "org_id", nullable = false)
    private Long orgId;
    @Column(nullable = false)
    private String eventType;
    @Column(length = 4000)
    private String question;
    private Instant createdAt = Instant.now();

    protected UsageEvent() {}
    public UsageEvent(Long orgId, String eventType, String question) {
        this.orgId = orgId; this.eventType = eventType; this.question = question;
    }
}
