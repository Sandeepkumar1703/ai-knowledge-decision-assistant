package com.example.assistant.api;

import com.example.assistant.api.ApiDtos.AssistantResponse;
import com.example.assistant.domain.Assistant;
import com.example.assistant.repository.AssistantRepository;
import com.example.assistant.security.CurrentTenant;
import com.example.assistant.service.embed.EmbedCodeGenerator;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.security.SecureRandom;
import java.util.Base64;

@RestController
@RequestMapping("/api/assistant")
public class AssistantController {
    private final AssistantRepository assistants;
    private final EmbedCodeGenerator embedCodeGenerator;

    public AssistantController(AssistantRepository assistants, EmbedCodeGenerator embedCodeGenerator) {
        this.assistants = assistants;
        this.embedCodeGenerator = embedCodeGenerator;
    }

    @GetMapping
    public AssistantResponse getAssistant(Authentication authentication) {
        Assistant assistant = find(authentication);
        return new AssistantResponse(assistant.getPublicToken(), assistant.isActive());
    }

    @PostMapping("/regenerate")
    public AssistantResponse regenerate(Authentication authentication) {
        Assistant assistant = find(authentication);
        assistant.setPublicToken(randomToken());
        assistants.save(assistant);
        return new AssistantResponse(assistant.getPublicToken(), assistant.isActive());
    }

    @GetMapping("/embed-code")
    public java.util.Map<String, String> embedCode(Authentication authentication) {
        String token = find(authentication).getPublicToken();
        String origin = ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString();
        return embedCodeGenerator.generate(origin, token);
    }

    private Assistant find(Authentication authentication) {
        Long orgId = CurrentTenant.fromAuthentication(authentication).orgId();
        return assistants.findByOrgId(orgId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Assistant not found"));
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
