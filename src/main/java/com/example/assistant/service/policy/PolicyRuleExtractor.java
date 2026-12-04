package com.example.assistant.service.policy;

import com.example.assistant.service.llm.LlmClient;
import com.example.assistant.service.retrieval.RetrievedChunk;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class PolicyRuleExtractor {
    private static final Set<String> ROOT_FIELDS = Set.of("rules");
    private static final Set<String> RULE_FIELDS =
            Set.of("field", "operator", "value", "kind", "sourceDoc", "page");
    private static final Set<String> OPERATORS = Set.of(">=", "<=", "==", "!=", "IN");
    private final LlmClient llm;
    private final ObjectMapper mapper;

    public PolicyRuleExtractor(LlmClient llm, ObjectMapper mapper) {
        this.llm = llm;
        this.mapper = mapper;
    }

    public List<PolicyRule> extractRules(String question, List<RetrievedChunk> chunks) {
        if (isLlmAvailable()) {
            try {
                String json = llm.generate(
                        "Extract only explicit policy rules from the supplied chunks. Return only strict JSON "
                                + "{\"rules\":[{\"field\":\"gpa\",\"operator\":\">=\",\"value\":8.0,"
                                + "\"kind\":\"REQUIREMENT\",\"sourceDoc\":\"file.pdf\",\"page\":1}]}. "
                                + "Use operators >=, <=, ==, !=, IN; kind REQUIREMENT or EXCLUSION. "
                                + "Every sourceDoc and page must exactly match a supplied chunk. Do not infer rules.",
                        context(chunks), question);
                return validate(json, chunks);
            } catch (RuntimeException ignored) {
                return regexFallback(chunks);
            }
        }
        return regexFallback(chunks);
    }

    private List<PolicyRule> validate(String raw, List<RetrievedChunk> chunks) {
        try {
            JsonNode root = mapper.readTree(raw);
            requireObjectFields(root, ROOT_FIELDS);
            JsonNode rulesNode = root.path("rules");
            if (!rulesNode.isArray() || rulesNode.size() > 100) throw new IllegalArgumentException("Invalid rules array");
            List<PolicyRule> rules = new ArrayList<>();
            for (JsonNode ruleNode : rulesNode) {
                requireObjectFields(ruleNode, RULE_FIELDS);
                String field = requiredText(ruleNode, "field", 64);
                String operator = requiredText(ruleNode, "operator", 2);
                String kindText = requiredText(ruleNode, "kind", 16);
                String sourceDoc = requiredText(ruleNode, "sourceDoc", 255);
                JsonNode value = ruleNode.get("value");
                JsonNode pageNode = ruleNode.get("page");
                if (!field.matches("[A-Za-z][A-Za-z0-9 _-]{0,63}") || !OPERATORS.contains(operator)
                        || value == null || value.isNull() || value.isObject()
                        || (value.isArray() && !isScalarArray(value))
                        || (operator.equals("IN") != value.isArray())
                        || pageNode == null || !pageNode.isIntegralNumber() || pageNode.intValue() < 1) {
                    throw new IllegalArgumentException("Invalid policy rule");
                }
                PolicyRule.Kind kind = PolicyRule.Kind.valueOf(kindText);
                int page = pageNode.intValue();
                boolean sourceExists = chunks.stream().anyMatch(chunk ->
                        chunk.filename().equals(sourceDoc) && chunk.page() == page);
                if (!sourceExists) throw new IllegalArgumentException("Rule source is not in retrieved context");
                rules.add(new PolicyRule(field, operator, value.deepCopy(), kind, sourceDoc, page));
            }
            return deduplicate(rules);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid LLM policy-rule JSON", ex);
        }
    }

    private void requireObjectFields(JsonNode node, Set<String> expected) {
        if (!node.isObject() || node.size() != expected.size()) throw new IllegalArgumentException("Unexpected JSON shape");
        Set<String> actual = new HashSet<>();
        node.fieldNames().forEachRemaining(actual::add);
        if (!actual.equals(expected)) throw new IllegalArgumentException("Unexpected JSON fields");
    }

    private String requiredText(JsonNode node, String field, int maxLength) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank() || value.asText().length() > maxLength) {
            throw new IllegalArgumentException("Invalid " + field);
        }
        return value.asText();
    }

    private boolean isLlmAvailable() {
        try {
            return llm.isAvailable();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private boolean isScalarArray(JsonNode value) {
        if (value.size() > 50) return false;
        for (JsonNode item : value) {
            if (!item.isValueNode() || item.isNull()) return false;
        }
        return true;
    }

    private List<PolicyRule> regexFallback(List<RetrievedChunk> chunks) {
        List<PolicyRule> rules = new ArrayList<>();
        Pattern minimum = Pattern.compile("(?i)\\b(gpa|grade point average|age|income|salary|years? of service|service years?)\\b.{0,35}?\\b(at least|minimum(?: of)?|no less than|>=|greater than or equal to)\\s*([0-9]+(?:\\.[0-9]+)?)");
        Pattern maximum = Pattern.compile("(?i)\\b(gpa|grade point average|age|income|salary|years? of service|service years?)\\b.{0,35}?\\b(at most|maximum(?: of)?|no more than|<=|less than or equal to)\\s*([0-9]+(?:\\.[0-9]+)?)");
        Pattern yearRange = Pattern.compile("(?i)\\b(?:be\\s+)?in\\s+year\\s+([0-9]+)\\s*(?:to|-)\\s*([0-9]+)");
        Pattern leaveEntitlement = Pattern.compile("(?i)\\b(?:employees?\\s+)?(?:receive|are entitled to|may take|allowed up to|up to)\\s+([0-9]+)\\s+(weeks?|days?|months?)\\s+of\\s+([a-z][a-z -]+?)(?=\\.|;|,|$)");
        Pattern sportsExclusion = Pattern.compile("(?i)\\b(?:not|no|without|must not|cannot)\\s+(?:hold|have|receive)\\s+(?:a|an|any)?\\s*(?:conflicting\\s+)?(?:full\\s+)?sports scholarship");
        Pattern sportsDisqualification = Pattern.compile("(?i)\\bconflicting\\s+(?:full\\s+)?sports scholarship\\b.{0,80}\\b(?:disqualif\\w*|ineligible|not eligible)\\b");
        Pattern genericExclusion = Pattern.compile("(?i)\\b(?:must not|cannot|not allowed to|not hold|not have|without)\\s+(?:a|an|any)?\\s*([a-z][a-z -]{2,40}?)(?=\\s+(?:and|or|if|when)\\b|[.;,]|$)");

        for (RetrievedChunk chunk : chunks) {
            Matcher matcher = minimum.matcher(chunk.text());
            while (matcher.find()) rules.add(rule(normalize(matcher.group(1)), ">=", number(matcher.group(3)),
                    PolicyRule.Kind.REQUIREMENT, chunk));
            matcher = maximum.matcher(chunk.text());
            while (matcher.find()) rules.add(rule(normalize(matcher.group(1)), "<=", number(matcher.group(3)),
                    PolicyRule.Kind.REQUIREMENT, chunk));
            matcher = yearRange.matcher(chunk.text());
            while (matcher.find()) {
                rules.add(rule("year", ">=", number(matcher.group(1)), PolicyRule.Kind.REQUIREMENT, chunk));
                rules.add(rule("year", "<=", number(matcher.group(2)), PolicyRule.Kind.REQUIREMENT, chunk));
            }
            matcher = leaveEntitlement.matcher(chunk.text());
            while (matcher.find()) {
                String field = normalize(matcher.group(3)) + "_" + matcher.group(2).toLowerCase(Locale.ROOT);
                rules.add(rule(field, "<=", number(matcher.group(1)), PolicyRule.Kind.REQUIREMENT, chunk));
            }
            matcher = sportsExclusion.matcher(chunk.text());
            if (matcher.find()) {
                rules.add(rule("sports_scholarship", "==", mapper.getNodeFactory().booleanNode(true),
                        PolicyRule.Kind.EXCLUSION, chunk));
            }
            matcher = sportsDisqualification.matcher(chunk.text());
            if (matcher.find()) {
                rules.add(rule("sports_scholarship", "==", mapper.getNodeFactory().booleanNode(true),
                        PolicyRule.Kind.EXCLUSION, chunk));
            }
            matcher = genericExclusion.matcher(chunk.text());
            while (matcher.find()) {
                String excluded = normalize(matcher.group(1));
                if (excluded.contains("sports") && excluded.contains("scholarship")) continue;
                rules.add(rule(excluded, "==", mapper.getNodeFactory().booleanNode(true),
                        PolicyRule.Kind.EXCLUSION, chunk));
            }
        }
        return deduplicate(rules);
    }

    private PolicyRule rule(String field, String operator, JsonNode value, PolicyRule.Kind kind, RetrievedChunk chunk) {
        return new PolicyRule(field, operator, value, kind, chunk.filename(), chunk.page());
    }

    private JsonNode number(String value) {
        return mapper.getNodeFactory().numberNode(Double.parseDouble(value));
    }

    private List<PolicyRule> deduplicate(List<PolicyRule> rules) {
        return List.copyOf(new LinkedHashSet<>(rules));
    }

    private String normalize(String field) {
        String normalized = field.toLowerCase(Locale.ROOT).replace('_', ' ').replace("grade point average", "gpa");
        return normalized.replaceAll("[^a-z0-9]+", "_").replaceAll("^_|_$", "");
    }

    private String context(List<RetrievedChunk> chunks) {
        StringBuilder context = new StringBuilder();
        for (RetrievedChunk chunk : chunks) {
            context.append("[").append(chunk.filename()).append(" — Page ").append(chunk.page()).append("] ")
                    .append(chunk.text()).append('\n');
        }
        return context.toString();
    }
}
