package com.example.assistant.service.decision;

public interface Decision<T> {
    DecisionResult<T> decide(DecisionInput in);
}
