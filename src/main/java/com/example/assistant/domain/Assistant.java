package com.example.assistant.domain;

import jakarta.persistence.*;

@Entity
@Table(name = "assistants", uniqueConstraints = @UniqueConstraint(columnNames = "org_id"))
public class Assistant {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "org_id", nullable = false)
    private Long orgId;
    @Column(nullable = false, unique = true)
    private String publicToken;
    @Column(nullable = false)
    private boolean active = true;

    protected Assistant() {}
    public Assistant(Long orgId, String publicToken) { this.orgId = orgId; this.publicToken = publicToken; }
    public Long getId() { return id; }
    public Long getOrgId() { return orgId; }
    public String getPublicToken() { return publicToken; }
    public void setPublicToken(String publicToken) { this.publicToken = publicToken; }
    public boolean isActive() { return active; }
}
