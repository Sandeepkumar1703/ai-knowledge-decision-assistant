package com.example.assistant.domain;

import jakarta.persistence.*;

@Entity
@Table(name = "users", uniqueConstraints = @UniqueConstraint(columnNames = "email"))
public class UserAccount {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "org_id", nullable = false)
    private Long orgId;
    @Column(nullable = false)
    private String email;
    @Column(nullable = false)
    private String passwordHash;

    protected UserAccount() {}
    public UserAccount(Long orgId, String email, String passwordHash) {
        this.orgId = orgId; this.email = email; this.passwordHash = passwordHash;
    }
    public Long getId() { return id; }
    public Long getOrgId() { return orgId; }
    public String getEmail() { return email; }
    public String getPasswordHash() { return passwordHash; }
}
