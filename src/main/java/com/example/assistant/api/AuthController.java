package com.example.assistant.api;

import com.example.assistant.api.ApiDtos.*;
import com.example.assistant.domain.Assistant;
import com.example.assistant.domain.Organization;
import com.example.assistant.domain.UserAccount;
import com.example.assistant.repository.AssistantRepository;
import com.example.assistant.repository.OrganizationRepository;
import com.example.assistant.repository.UserRepository;
import com.example.assistant.security.CurrentTenant;
import com.example.assistant.security.JwtService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.security.SecureRandom;
import java.util.Base64;

@RestController
public class AuthController {
    private final OrganizationRepository organizations;
    private final UserRepository users;
    private final AssistantRepository assistants;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public AuthController(OrganizationRepository organizations, UserRepository users,
                          AssistantRepository assistants, PasswordEncoder passwordEncoder,
                          JwtService jwtService) {
        this.organizations = organizations;
        this.users = users;
        this.assistants = assistants;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    @PostMapping("/api/auth/register")
    @Transactional
    public ResponseEntity<TokenResponse> register(@Valid @RequestBody RegisterRequest request) {
        if (users.findByEmailIgnoreCase(request.email()).isPresent()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }
        Organization organization = organizations.save(new Organization(request.orgName().trim()));
        UserAccount user = users.save(new UserAccount(organization.getId(),
                request.email().trim().toLowerCase(), passwordEncoder.encode(request.password())));
        assistants.save(new Assistant(organization.getId(), randomToken()));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new TokenResponse(jwtService.createAdminToken(organization.getId(), user.getId())));
    }

    @PostMapping("/api/auth/login")
    public ResponseEntity<TokenResponse> login(@Valid @RequestBody LoginRequest request) {
        var user = users.findByEmailIgnoreCase(request.email().trim())
                .filter(candidate -> passwordEncoder.matches(request.password(), candidate.getPasswordHash()))
                .orElse(null);
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.ok(new TokenResponse(jwtService.createAdminToken(user.getOrgId(), user.getId())));
    }

    @GetMapping("/api/org/me")
    public OrgResponse orgMe(Authentication authentication) {
        Long orgId = CurrentTenant.fromAuthentication(authentication).orgId();
        Organization organization = organizations.findById(orgId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Organization not found"));
        return new OrgResponse(organization.getId(), organization.getName());
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static class ApiException extends RuntimeException {
        ApiException(HttpStatus status, String message) { super(message); }
    }
}
