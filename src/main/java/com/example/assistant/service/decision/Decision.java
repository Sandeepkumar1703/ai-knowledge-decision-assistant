package com.example.assistant.service.decision;

/**
 * Extension point for typed System 1 decisions.
 *
 * <p>Any component returning a typed decision, such as a boolean, choice, or score with
 * confidence, can implement this interface. This includes a trained System 1 model such
 * as Laya. The current implementations are deterministic, rule-based System 1 decisions.</p>
 *
 * @param <T> the type of the decision value
 */
public interface Decision<T> {
    DecisionResult<T> decide(DecisionInput in);
}
