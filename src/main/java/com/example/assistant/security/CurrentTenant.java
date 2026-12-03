package com.example.assistant.security;

import org.springframework.security.core.Authentication;

public record CurrentTenant(Long orgId) {
    public static CurrentTenant fromAuthentication(Authentication authentication) {
        Object details = authentication.getDetails();
        if (details instanceof Long orgId) return new CurrentTenant(orgId);
        throw new IllegalStateException("Missing tenant identity");
    }
}
