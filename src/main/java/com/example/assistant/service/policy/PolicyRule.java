package com.example.assistant.service.policy;

import com.fasterxml.jackson.databind.JsonNode;

public record PolicyRule(String field, String operator, JsonNode value, Kind kind, String sourceDoc, int page) {
    public enum Kind { REQUIREMENT, EXCLUSION }
}
