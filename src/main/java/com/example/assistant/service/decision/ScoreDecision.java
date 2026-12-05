package com.example.assistant.service.decision;

import com.example.assistant.service.policy.PolicyRule;
import com.example.assistant.service.retrieval.RetrievedChunk;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class ScoreDecision implements Decision<Double> {
    @Override
    public DecisionResult<Double> decide(DecisionInput in) {
        double score = in.chunks().stream().mapToDouble(chunk -> Math.min(1.0, chunk.score())).average().orElse(0.0);
        String source = in.chunks().isEmpty() ? "No retrieved source" :
                in.chunks().get(0).filename() + " — Page " + in.chunks().get(0).page();
        return new DecisionResult<>("score", score, score, source);
    }

    public DecisionResult<Double> scorePolicySupport(List<RetrievedChunk> selectedChunks, List<PolicyRule> rules) {
        if (rules.isEmpty()) {
            return new DecisionResult<>("score", 0.0, 0.0, "No extracted policy rules to verify");
        }

        List<String> supportedSources = new ArrayList<>();
        int supportedRules = 0;
        for (PolicyRule rule : rules) {
            RetrievedChunk supportingChunk = selectedChunks.stream()
                    .filter(chunk -> chunk.filename().equals(rule.sourceDoc()) && chunk.page() == rule.page())
                    .filter(chunk -> supportsRule(rule, chunk.text()))
                    .findFirst().orElse(null);
            if (supportingChunk != null) {
                supportedRules++;
                supportedSources.add("[" + supportingChunk.filename() + " - Page " + supportingChunk.page() + "]");
            }
        }

        double score = (double) supportedRules / rules.size();
        String evidence = supportedSources.isEmpty()
                ? "No selected retrieved text directly supports the extracted policy rules"
                : String.join(", ", supportedSources.stream().distinct().toList());
        return new DecisionResult<>("score", score, score, evidence);
    }

    private boolean supportsRule(PolicyRule rule, String text) {
        String field = rule.field().toLowerCase(Locale.ROOT).replace('_', ' ');
        String fieldTerms = field.replaceAll("\\b(weeks?|days?|months?)\\b", "").trim();
        int fieldStart = text.length();
        int fieldEnd = -1;
        for (String term : fieldTerms.split("\\s+")) {
            if (term.isBlank()) continue;
            Matcher fieldMatcher = Pattern.compile("(?i)\\b" + Pattern.quote(term) + "\\b").matcher(text);
            if (!fieldMatcher.find()) return false;
            fieldStart = Math.min(fieldStart, fieldMatcher.start());
            fieldEnd = Math.max(fieldEnd, fieldMatcher.end());
        }
        if (fieldEnd < 0 || fieldEnd - fieldStart > 80) return false;
        String fieldContext = text.substring(Math.max(0, fieldStart - 60),
                Math.min(text.length(), fieldEnd + 60));

        if (rule.kind() == PolicyRule.Kind.EXCLUSION) {
            return Pattern.compile("(?i)\\b(?:not|no|without|cannot|can't|exclude|disqualif\\w*)\\b")
                    .matcher(fieldContext).find() && valueIsPresent(rule, text);
        }
        if (!valueIsPresent(rule, text)) return false;

        return switch (rule.operator()) {
            case ">=" -> Pattern.compile("(?i)\\b(?:at least|minimum|no less than|greater than or equal to|or more|between)\\b|>=")
                    .matcher(text).find() || isYearRange(rule, text);
            case "<=" -> Pattern.compile("(?i)\\b(?:at most|maximum|up to|no more than|not more than|less than or equal to|between)\\b|<=")
                    .matcher(text).find() || isYearRange(rule, text)
                    || field.endsWith(" weeks") && Pattern.compile("(?i)\\b(?:receive|entitled|allowed|may take)\\b")
                    .matcher(text).find();
            case "==", "!=", "IN" -> true;
            default -> false;
        };
    }

    private boolean isYearRange(PolicyRule rule, String text) {
        return rule.field().equalsIgnoreCase("year")
                && Pattern.compile("(?i)\\byear\\s+[0-9]+\\s*(?:to|-)\\s*[0-9]+\\b").matcher(text).find();
    }

    private boolean valueIsPresent(PolicyRule rule, String text) {
        if (rule.value().isBoolean()) {
            return rule.kind() == PolicyRule.Kind.EXCLUSION || text.toLowerCase(Locale.ROOT).contains("must")
                    || text.toLowerCase(Locale.ROOT).contains("require");
        }
        if (rule.value().isNumber()) {
            Matcher matcher = Pattern.compile("(?<!\\d)[0-9]+(?:\\.[0-9]+)?(?!\\d)").matcher(text);
            BigDecimal expected = rule.value().decimalValue();
            while (matcher.find()) {
                if (new BigDecimal(matcher.group()).compareTo(expected) == 0) return true;
            }
            return false;
        }
        String value = rule.value().asText();
        return text.toLowerCase(Locale.ROOT).contains(value.toLowerCase(Locale.ROOT));
    }
}
