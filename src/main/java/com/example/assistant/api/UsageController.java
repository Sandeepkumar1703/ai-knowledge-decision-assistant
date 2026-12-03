package com.example.assistant.api;

import com.example.assistant.domain.UsageEvent;
import com.example.assistant.repository.UsageEventRepository;
import com.example.assistant.security.CurrentTenant;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/usage")
public class UsageController {
    private final UsageEventRepository usage;
    public UsageController(UsageEventRepository usage) { this.usage = usage; }

    @GetMapping
    public Map<String, Long> usage(Authentication authentication) {
        Long orgId = CurrentTenant.fromAuthentication(authentication).orgId();
        return Map.of(
                "asked", usage.countByOrgIdAndEventType(orgId, "asked"),
                "answered", usage.countByOrgIdAndEventType(orgId, "answered"),
                "unableToAnswer", usage.countByOrgIdAndEventType(orgId, "unable_to_answer"),
                "needsHumanReview", usage.countByOrgIdAndEventType(orgId, "needs_human_review"));
    }
}
