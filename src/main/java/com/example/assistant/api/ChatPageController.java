package com.example.assistant.api;

import com.example.assistant.repository.AssistantRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.server.ResponseStatusException;

@Controller
public class ChatPageController {
    private final AssistantRepository assistants;
    public ChatPageController(AssistantRepository assistants) { this.assistants = assistants; }

    @GetMapping("/a/{token}")
    public String chat(@PathVariable String token) {
        assistants.findByPublicTokenAndActiveTrue(token)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Assistant not found or inactive"));
        return "forward:/chat.html?token=" + token;
    }
}
