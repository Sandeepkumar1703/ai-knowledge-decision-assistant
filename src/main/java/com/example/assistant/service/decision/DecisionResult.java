package com.example.assistant.service.decision;

public record DecisionResult<T>(String type, T value, double confidence, String evidence) {}
