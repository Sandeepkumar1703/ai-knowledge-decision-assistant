package com.example.assistant.service.classifier;

import org.springframework.stereotype.Component;
import java.util.Locale;

@Component
public class QuestionClassifier {
    public enum QuestionType { DIRECT_INFO, POLICY, PROCEDURAL, MULTI_CONDITION_DECISION, COMPARISON, OUT_OF_SCOPE }

    public QuestionType classify(String question) {
        String q = question.toLowerCase(Locale.ROOT);
        if (q.matches(".*(am i eligible|eligib|qualif|can i|get merit|with .*(gpa|year|scholarship)).*"))
            return QuestionType.MULTI_CONDITION_DECISION;
        if (q.matches(".*(versus| vs |compare|difference|better).*")) return QuestionType.COMPARISON;
        if (q.matches(".*(how (do|to)|steps|process|procedure|apply).*")) return QuestionType.PROCEDURAL;
        if (q.matches(".*(policy|rules|rule|allowed|requirement|must).*")) return QuestionType.POLICY;
        return QuestionType.DIRECT_INFO;
    }
}
