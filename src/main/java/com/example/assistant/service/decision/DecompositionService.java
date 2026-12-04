package com.example.assistant.service.decision;

import com.example.assistant.service.classifier.QuestionClassifier;
import com.example.assistant.service.llm.LlmClient;
import com.example.assistant.service.policy.PolicyRule;
import com.example.assistant.service.retrieval.RetrievedChunk;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class DecompositionService {
    private static final Set<String> DECOMPOSITION_FIELDS =
            Set.of("questionType", "facts", "decisionsNeeded", "missingFacts");
    private static final Set<String> FACT_FIELDS = Set.of("name", "value", "type");
    private final LlmClient llm;
    private final ObjectMapper mapper;

    public DecompositionService(LlmClient llm, ObjectMapper mapper) {
        this.llm = llm;
        this.mapper = mapper;
    }

    public Decomposition decompose(String question, QuestionClassifier.QuestionType questionType,
                                   List<RetrievedChunk> chunks, List<PolicyRule> rules) {
        if (isLlmAvailable()) {
            try {
                String json = llm.generate(
                        "Analyze the decision question using only the supplied policy context. Return one JSON object with exactly these fields: "
                                + "{\"questionType\":\"" + questionType.name()
                                + "\",\"facts\":[{\"name\":\"canonical field name\",\"value\":true,\"type\":\"BOOLEAN\"}],"
                                + "\"decisionsNeeded\":[\"BOOLEAN\",\"CHOICE\",\"SCORE\"],\"missingFacts\":[]}. "
                                + "Fact types must be NUMBER, STRING, BOOLEAN, or ARRAY. Use JSON values, no markdown and no extra fields.",
                        context(chunks), question);
                return validate(json, questionType);
            } catch (RuntimeException ignored) {
                return regexFallback(question, questionType, rules);
            }
        }
        return regexFallback(question, questionType, rules);
    }

    public Decomposition withRuleRequirements(Decomposition decomposition, List<PolicyRule> rules) {
        Set<String> facts = new HashSet<>();
        decomposition.facts().forEach(fact -> facts.add(normalize(fact.name())));
        LinkedHashSet<String> missing = new LinkedHashSet<>(decomposition.missingFacts());
        for (PolicyRule rule : rules) {
            if (!facts.contains(normalize(rule.field()))) missing.add(rule.field());
        }
        return decomposition.withMissingFacts(List.copyOf(missing));
    }

    private Decomposition validate(String raw, QuestionClassifier.QuestionType expectedType) {
        try {
            JsonNode root = mapper.readTree(raw);
            requireObjectFields(root, DECOMPOSITION_FIELDS);
            if (!root.path("questionType").isTextual()
                    || !expectedType.name().equals(root.path("questionType").asText())) {
                throw new IllegalArgumentException("Invalid decomposition questionType");
            }
            JsonNode factsNode = root.path("facts");
            JsonNode decisionsNode = root.path("decisionsNeeded");
            JsonNode missingNode = root.path("missingFacts");
            if (!factsNode.isArray() || factsNode.size() > 40
                    || !decisionsNode.isArray() || decisionsNode.isEmpty() || !missingNode.isArray()) {
                throw new IllegalArgumentException("Invalid decomposition arrays");
            }

            List<Decomposition.Fact> facts = new ArrayList<>();
            Set<String> names = new HashSet<>();
            for (JsonNode fact : factsNode) {
                requireObjectFields(fact, FACT_FIELDS);
                String name = requiredText(fact, "name", 64);
                String type = requiredText(fact, "type", 16);
                JsonNode value = fact.get("value");
                if (!name.matches("[A-Za-z][A-Za-z0-9 _-]{0,63}") || value == null || value.isNull()
                        || !validFactValue(type, value) || !names.add(normalize(name))) {
                    throw new IllegalArgumentException("Invalid decomposition fact");
                }
                facts.add(new Decomposition.Fact(name, value.deepCopy(), type));
            }

            List<Decomposition.DecisionKind> decisions = new ArrayList<>();
            Set<Decomposition.DecisionKind> uniqueDecisions = new HashSet<>();
            for (JsonNode decision : decisionsNode) {
                if (!decision.isTextual()) throw new IllegalArgumentException("Invalid decision kind");
                Decomposition.DecisionKind kind = Decomposition.DecisionKind.valueOf(decision.asText());
                if (!uniqueDecisions.add(kind)) throw new IllegalArgumentException("Duplicate decision kind");
                decisions.add(kind);
            }

            List<String> missing = new ArrayList<>();
            for (JsonNode field : missingNode) {
                if (!field.isTextual() || field.asText().isBlank() || field.asText().length() > 64) {
                    throw new IllegalArgumentException("Invalid missing fact");
                }
                missing.add(field.asText());
            }
            return new Decomposition(expectedType.name(), facts, decisions, missing, "LLM");
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid LLM decomposition JSON", ex);
        }
    }

    private void requireObjectFields(JsonNode node, Set<String> expected) {
        if (!node.isObject() || node.size() != expected.size()) {
            throw new IllegalArgumentException("Unexpected JSON object shape");
        }
        Set<String> actual = new HashSet<>();
        node.fieldNames().forEachRemaining(actual::add);
        if (!expected.equals(actual)) throw new IllegalArgumentException("Unexpected JSON fields");
    }

    private String requiredText(JsonNode node, String field, int maxLength) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank() || value.asText().length() > maxLength) {
            throw new IllegalArgumentException("Invalid " + field);
        }
        return value.asText();
    }

    private boolean validFactValue(String type, JsonNode value) {
        return switch (type) {
            case "NUMBER" -> value.isNumber();
            case "STRING" -> value.isTextual();
            case "BOOLEAN" -> value.isBoolean();
            case "ARRAY" -> isScalarArray(value);
            default -> false;
        };
    }

    private boolean isLlmAvailable() {
        try {
            return llm.isAvailable();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private boolean isScalarArray(JsonNode value) {
        if (!value.isArray() || value.size() > 50) return false;
        for (JsonNode item : value) {
            if (!item.isValueNode() || item.isNull()) return false;
        }
        return true;
    }

    private Decomposition regexFallback(String question, QuestionClassifier.QuestionType type, List<PolicyRule> rules) {
        List<Decomposition.Fact> facts = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (PolicyRule rule : rules) {
            String field = normalize(rule.field());
            if (!seen.add(field)) continue;
            JsonNode value = extractFact(question, rule);
            if (value != null) {
                facts.add(new Decomposition.Fact(rule.field(), value, factType(value)));
            }
        }
        if (seen.add("gpa")) {
            JsonNode gpa = numberFact(question, "(?:gpa|grade point average)\\s*(?:is|of|=)?\\s*([0-9]+(?:\\.[0-9]+)?)");
            if (gpa != null) facts.add(new Decomposition.Fact("gpa", gpa, "NUMBER"));
        }
        if (seen.add("year")) {
            JsonNode year = numberFact(question, "(?:([1-9][0-9]*)\\s*(?:st|nd|rd|th)?\\s+year|year\\s*(?:is|=)?\\s*([1-9][0-9]*))");
            if (year != null) {
                JsonNode numeric = year.isArray() ? year.get(0) : year;
                facts.add(new Decomposition.Fact("year", numeric, "NUMBER"));
            }
        }
        return new Decomposition(type.name(), facts,
                List.of(Decomposition.DecisionKind.BOOLEAN, Decomposition.DecisionKind.CHOICE,
                        Decomposition.DecisionKind.SCORE), List.of(), "REGEX_FALLBACK");
    }

    private JsonNode extractFact(String question, PolicyRule rule) {
        JsonNode expected = rule.value();
        String field = normalize(rule.field());
        if (expected.isBoolean() || rule.kind() == PolicyRule.Kind.EXCLUSION) {
            Boolean booleanValue = extractBoolean(question, field);
            return booleanValue == null ? null : mapper.getNodeFactory().booleanNode(booleanValue);
        }
        if (expected.isNumber()) {
            String fieldPattern = fieldPattern(field);
            Matcher adjacent = Pattern.compile("(?i)" + fieldPattern
                    + "\\s*(?:is|of|=|:)?\\s*([0-9]+(?:\\.[0-9]+)?)").matcher(question);
            if (adjacent.find()) return mapper.getNodeFactory().numberNode(Double.parseDouble(adjacent.group(1)));
            String duration = durationFactPattern(field);
            if (duration != null) {
                Matcher durationMatcher = Pattern.compile("(?i)" + duration).matcher(question);
                if (durationMatcher.find()) return mapper.getNodeFactory().numberNode(Double.parseDouble(durationMatcher.group(1)));
            }
            if (field.equals("year")) {
                JsonNode year = numberFact(question, "(?:([1-9][0-9]*)\\s*(?:st|nd|rd|th)?\\s+year|year\\s*(?:is|=)?\\s*([1-9][0-9]*))");
                if (year != null) return year.isArray() ? year.get(0) : year;
            }
            return null;
        }
        if (expected.isTextual()) {
            Matcher matcher = Pattern.compile("(?i)" + fieldPattern(field)
                    + "\\s*(?:is|=|:)\\s*([A-Za-z][A-Za-z0-9 _-]{0,63})").matcher(question);
            if (matcher.find()) return mapper.getNodeFactory().textNode(matcher.group(1).trim());
        }
        return null;
    }

    private Boolean extractBoolean(String question, String field) {
        String lower = question.toLowerCase(Locale.ROOT);
        if (field.equals("sports_scholarship")) {
            if (!lower.contains("sports") || !lower.contains("scholarship")) return null;
            return !Pattern.compile("(?i)\\b(?:no|not|without|don't|do not|doesn't|does not)\\b.{0,30}\\b(?:have|hold|receive)?\\s*(?:a|an)?\\s*(?:conflicting\\s+)?(?:full\\s+)?sports scholarship").matcher(question).find();
        }
        String phrase = field.replace('_', ' ');
        if (!lower.contains(phrase)) return null;
        return !Pattern.compile("(?i)\\b(?:no|not|without|don't|do not|doesn't|does not)\\b.{0,30}\\b" + fieldPattern(field)).matcher(question).find();
    }

    private JsonNode numberFact(String question, String regex) {
        Matcher matcher = Pattern.compile(regex, Pattern.CASE_INSENSITIVE).matcher(question);
        if (!matcher.find()) return null;
        String number = matcher.group(1) == null ? matcher.group(2) : matcher.group(1);
        return mapper.getNodeFactory().numberNode(Double.parseDouble(number));
    }

    private String durationFactPattern(String field) {
        Matcher matcher = Pattern.compile("^(.*)_(weeks|days|months)$").matcher(field);
        if (!matcher.matches()) return null;
        String unit = matcher.group(2).replaceAll("s$", "");
        return "([0-9]+(?:\\.[0-9]+)?)\\s*" + unit + "s?\\s+of\\s+"
                + fieldPattern(matcher.group(1));
    }

    private String fieldPattern(String field) {
        if (field.equals("gpa")) return "(?:gpa|grade point average)";
        return Arrays.stream(field.split("_")).map(Pattern::quote).collect(java.util.stream.Collectors.joining("[ _-]+"));
    }

    private String factType(JsonNode value) {
        if (value.isNumber()) return "NUMBER";
        if (value.isBoolean()) return "BOOLEAN";
        if (value.isArray()) return "ARRAY";
        return "STRING";
    }

    private String normalize(String value) {
        String normalized = value.toLowerCase(Locale.ROOT).replace('_', ' ').replace("grade point average", "gpa");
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
