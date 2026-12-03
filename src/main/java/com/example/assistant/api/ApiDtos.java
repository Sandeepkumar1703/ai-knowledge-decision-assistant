package com.example.assistant.api;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public final class ApiDtos {
    private ApiDtos() {}

    public record RegisterRequest(
            @NotBlank @Size(max = 200) String orgName,
            @Email @NotBlank String email,
            @Size(min = 8, max = 128) String password) {}

    public record LoginRequest(@Email @NotBlank String email, @NotBlank String password) {}
    public record TokenResponse(String accessToken, String tokenType) {
        public TokenResponse(String accessToken) { this(accessToken, "bearer"); }
    }
    public record OrgResponse(Long id, String name) {}
    public record AssistantResponse(String publicToken, boolean active) {}
}
