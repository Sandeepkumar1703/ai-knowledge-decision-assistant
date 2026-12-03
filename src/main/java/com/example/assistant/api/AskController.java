package com.example.assistant.api;

import com.example.assistant.domain.Assistant;
import com.example.assistant.repository.AssistantRepository;
import com.example.assistant.service.pipeline.AskPipeline;
import com.example.assistant.service.pipeline.AskResponse;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class AskController {
    private final AssistantRepository assistants;
    private final AskPipeline pipeline;

    public AskController(AssistantRepository assistants, AskPipeline pipeline) {
        this.assistants = assistants; this.pipeline = pipeline;
    }

    public record AskRequest(String token, @NotBlank @Size(max = 2000) String question) {}

    @PostMapping("/api/ask")
    public AskResponse ask(@RequestHeader(value = "Authorization", required = false) String authorization,
                           @RequestBody AskRequest request) {
        if (authorization != null && authorization.startsWith("Bearer "))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Admin JWT is not accepted on the public ask endpoint");
        if (request == null || request.token() == null || request.token().isBlank())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Assistant token is required");
        if (request.question() == null || request.question().isBlank())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Question cannot be empty");
        if (request.question().length() > 2000)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Question is limited to 2000 characters");
        Assistant assistant = assistants.findByPublicTokenAndActiveTrue(request.token())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid or inactive assistant token"));
        try { return pipeline.ask(assistant.getOrgId(), request.question()); }
        catch (IllegalArgumentException ex) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage()); }
    }
}
