package com.example.assistant.api;

import com.example.assistant.domain.Organization;
import com.example.assistant.repository.AssistantRepository;
import com.example.assistant.repository.OrganizationRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.HtmlUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

@Controller
public class ChatPageController {
    private static final String ORGANIZATION_NAME_ATTRIBUTE = "data-organization-name=\"\"";

    private final AssistantRepository assistants;
    private final OrganizationRepository organizations;
    private final String chatPageTemplate;

    public ChatPageController(AssistantRepository assistants, OrganizationRepository organizations) {
        this.assistants = assistants;
        this.organizations = organizations;
        try (InputStream input = ChatPageController.class.getResourceAsStream("/static/chat.html")) {
            if (input == null) throw new IllegalStateException("Chat page template is missing");
            chatPageTemplate = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException("Could not load chat page template", exception);
        }
        if (!chatPageTemplate.contains(ORGANIZATION_NAME_ATTRIBUTE)) {
            throw new IllegalStateException("Chat page template has no organization name attribute");
        }
    }

    @GetMapping("/a/{token}")
    public ResponseEntity<String> chat(@PathVariable String token) {
        var assistant = assistants.findByPublicTokenAndActiveTrue(token)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Assistant not found or inactive"));
        String organizationName = organizations.findById(assistant.getOrgId())
                .map(Organization::getName)
                .filter(name -> !name.isBlank())
                .map(HtmlUtils::htmlEscape)
                .orElse("");
        String chatPage = chatPageTemplate.replace(ORGANIZATION_NAME_ATTRIBUTE,
                "data-organization-name=\"" + organizationName + "\"");
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "html", StandardCharsets.UTF_8))
                .body(chatPage);
    }
}
