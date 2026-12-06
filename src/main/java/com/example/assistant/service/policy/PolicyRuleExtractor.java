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
    private static final Map<String, Integer> ORDINAL_NUMBERS = Map.of(
            "first", 1, "second", 2, "third", 3, "fourth", 4, "fifth", 5, "sixth", 6);
    private static final String NUMBER = "[0-9]+(?:\\.[0-9]+)?";
    private static final String PERCENT = "(?:\\s*(?:percent|%))?";
    private static final Pattern NUMERIC_FIELDS = Pattern.compile(
            "(?i)\\b(?:grade point average|grade average|years? of service|service years?|performance rating|"
                    + "attendance|cgpa|gpa|age|income|salary)\\b");
    private static final Pattern MINIMUM = Pattern.compile(
            "(?i)\\b(?:at least|minimum(?:\\s+of)?|no less than|greater than or equal to|>=)\\s*(" + NUMBER + ")" + PERCENT
                    + "|\\b(" + NUMBER + ")" + PERCENT + "\\s+or more\\b");
    private static final Pattern MAXIMUM = Pattern.compile(
            "(?i)\\b(?:at most|not more than|maximum(?:\\s+of)?|no more than|less than or equal to|<=)\\s*(" + NUMBER + ")" + PERCENT);
    private static final Pattern BETWEEN = Pattern.compile(
            "(?i)\\bbetween\\s*(" + NUMBER + ")" + PERCENT + "\\s+and\\s+(" + NUMBER + ")" + PERCENT);
    private static final Pattern MINIMUM_YEAR = Pattern.compile(
            "(?i)\\b(?:(first|second|third|fourth|fifth|sixth|[1-6](?:st|nd|rd|th)?)\\s*-?\\s*year"
                    + "\\s+(?:or\\s+)?above|year\\s+([1-6])\\s+(?:or\\s+)?above)\\b");
    private static final Pattern RENEWAL_SENTENCE = Pattern.compile("(?i)\\brenewals?\\b");
    private static final Pattern QUALITATIVE_STANDING = Pattern.compile(
            "(?i)\\b(?:good\\s+)?academic\\s+standing\\b");
    private static final Pattern GENERIC_MANDATORY_BOILERPLATE = Pattern.compile(
            "(?i)\\b(?:applicants?\\s+must\\s+meet\\s+every\\s+mandatory\\s+criterion|"
                    + "an?\\s+applicant\\s+must\\s+satisfy\\s+all\\s+of\\s+the\\s+following\\s+requirements)\\b");
    private static final Pattern MISSING_RECORD_REVIEW = Pattern.compile(
            "(?i)\\b(?:if a required record is missing|status cannot be confirmed|"
                    + "referred for manual review)\\b");
    private static final Pattern NO_ACTIVE_DISCIPLINARY_SUSPENSION = Pattern.compile(
            "(?i)\\bno\\s+active\\s+major\\s+disciplinary\\s+suspension\\b");
    private static final Pattern POLICY_CONDITION = Pattern.compile(
            "(?i)\\b(?:must|have to|has to|need to|needs to|required|requires?|only if|eligible|eligibility|"
                    + "qualif\\w*|cannot|can't|not allowed to|disqualif\\w*|at least|minimum|"
                    + "no less than|at most|not more than|maximum|between|or more)\\b");
    private final LlmClient llm;
    private final ObjectMapper mapper;

    public PolicyRuleExtractor(LlmClient llm, ObjectMapper mapper) {
        this.llm = llm;
        this.mapper = mapper;
    }

    public List<PolicyRule> extractRules(String question, List<RetrievedChunk> chunks) {
        List<RetrievedChunk> eligibilityChunks = withoutRenewalSentences(chunks);
        if (eligibilityChunks.isEmpty()) return List.of();
        if (isLlmAvailable()) {
            try {
                String json = llm.generate(
                        "Extract only explicit policy rules from the supplied chunks. Return only strict JSON "
                                + "{\"rules\":[{\"field\":\"gpa\",\"operator\":\">=\",\"value\":8.0,"
                                + "\"kind\":\"REQUIREMENT\",\"sourceDoc\":\"file.pdf\",\"page\":1}]}. "
                                + "Use operators >=, <=, ==, !=, IN; kind REQUIREMENT or EXCLUSION. "
                                + "Every sourceDoc and page must exactly match a supplied chunk. Do not infer rules. "
                                + "Do not make qualitative criteria such as good academic standing into mandatory rules.",
                        context(eligibilityChunks), question);
                return validate(json, eligibilityChunks);
            } catch (RuntimeException ignored) {
                return regexFallback(eligibilityChunks);
            }
        }
        return regexFallback(eligibilityChunks);
    }

    private List<RetrievedChunk> withoutRenewalSentences(List<RetrievedChunk> chunks) {
        List<RetrievedChunk> filtered = new ArrayList<>();
        for (RetrievedChunk chunk : chunks) {
            String text = Arrays.stream(chunk.text().split("(?<=[.!?])\\s+"))
                    .filter(sentence -> !RENEWAL_SENTENCE.matcher(sentence).find())
                    .collect(java.util.stream.Collectors.joining(" "));
            if (!text.isBlank()) {
                filtered.add(new RetrievedChunk(chunk.orgId(), chunk.docId(), chunk.filename(), chunk.page(),
                        chunk.chunkIndex(), text, chunk.score()));
            }
        }
        return List.copyOf(filtered);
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
                if (isQualitativeStandingField(field)) continue;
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
        Pattern yearRange = Pattern.compile("(?i)\\b(?:be\\s+)?in\\s+year\\s+([0-9]+)\\s*(?:to|-)\\s*([0-9]+)");
        Pattern leaveEntitlement = Pattern.compile("(?i)\\b(?:employees?\\s+)?(?:receive|are entitled to|may take|allowed up to|up to)\\s+([0-9]+)\\s+(weeks?|days?|months?)\\s+of\\s+([a-z][a-z -]+?)(?=\\.|;|,|$)");
        Pattern sportsExclusion = Pattern.compile("(?i)\\b(?:not|no|without|must not|cannot)\\s+(?:hold|have|receive)\\s+(?:a|an|any)?\\s*(?:conflicting\\s+)?(?:full\\s+)?sports scholarship");
        Pattern sportsDisqualification = Pattern.compile("(?i)\\bconflicting\\s+(?:full\\s+)?sports scholarship\\b.{0,80}\\b(?:disqualif\\w*|ineligible|not eligible)\\b");
        Pattern genericExclusion = Pattern.compile("(?i)\\b(?:must not|cannot|not allowed to|not hold|not have|without|no)\\s+(?:a|an|any)?\\s*([a-z][a-z -]{2,40}?)(?=\\s+(?:and|or|if|when)\\b|[.;,]|$)");

        for (RetrievedChunk chunk : chunks) {
            int firstRuleForChunk = rules.size();
            addNumericRules(chunk, rules);
            Matcher matcher = yearRange.matcher(chunk.text());
            while (matcher.find()) {
                rules.add(rule("year", ">=", number(matcher.group(1)), PolicyRule.Kind.REQUIREMENT, chunk));
                rules.add(rule("year", "<=", number(matcher.group(2)), PolicyRule.Kind.REQUIREMENT, chunk));
            }
            matcher = MINIMUM_YEAR.matcher(chunk.text());
            while (matcher.find()) {
                String ordinal = matcher.group(1);
                int minimumYear = ordinal == null ? Integer.parseInt(matcher.group(2)) : ordinalNumber(ordinal);
                rules.add(rule("year", ">=", number(Integer.toString(minimumYear)),
                        PolicyRule.Kind.REQUIREMENT, chunk));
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
            if (NO_ACTIVE_DISCIPLINARY_SUSPENSION.matcher(chunk.text()).find()) {
                rules.add(rule("active_major_disciplinary_suspension", "==",
                        mapper.getNodeFactory().booleanNode(true), PolicyRule.Kind.EXCLUSION, chunk));
            }
            matcher = genericExclusion.matcher(chunk.text());
            while (matcher.find()) {
                String excluded = normalize(matcher.group(1));
                if (excluded.contains("sports") && excluded.contains("scholarship")) continue;
                rules.add(rule(excluded, "==", mapper.getNodeFactory().booleanNode(true),
                        PolicyRule.Kind.EXCLUSION, chunk));
            }
            if (hasUnsupportedMandatoryClause(chunk.text(), rules.subList(firstRuleForChunk, rules.size()))) {
                throw new IllegalArgumentException("Unsupported policy rule in regex fallback");
            }
        }
        return deduplicate(rules);
    }

    private boolean hasUnsupportedMandatoryClause(String text, List<PolicyRule> extractedRules) {
        for (String sentence : text.split("(?<=[.!?])\\s+")) {
            if (MISSING_RECORD_REVIEW.matcher(sentence).find()) continue;
            sentence = GENERIC_MANDATORY_BOILERPLATE.matcher(sentence).replaceAll("");
            boolean mandatoryScope = false;
            String clauses = sentence.replaceAll("(?i)(\\bbetween\\s+" + NUMBER + PERCENT
                    + ")\\s+and\\s+(" + NUMBER + PERCENT + ")", "$1 AND_RANGE $2")
                    .replaceAll("(?i)\\bor\\s+above\\b", "OR_ABOVE")
                    .replaceAll("(?i)\\bor\\s+more\\b", "OR_MORE");
            for (String rawClause : clauses.split("(?i)[,;]|\\b(?:and|or)\\b")) {
                String clause = rawClause.replace("OR_ABOVE", "or above").replace("OR_MORE", "or more");
                if (QUALITATIVE_STANDING.matcher(clause).find()) continue;
                if (POLICY_CONDITION.matcher(clause).find()) mandatoryScope = true;
                if (mandatoryScope && !clause.isBlank() && !matchesExtractedRule(clause, extractedRules)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean matchesExtractedRule(String clause, List<PolicyRule> rules) {
        return rules.stream().anyMatch(rule -> matchesExtractedRule(clause, rule));
    }

    private boolean matchesExtractedRule(String clause, PolicyRule rule) {
        String normalizedField = normalize(rule.field());
        String fieldExpression = switch (normalizedField) {
            case "gpa" -> "(?:gpa|cgpa|grade point average|grade average)";
            case "year" -> "years?";
            case "years_of_service" -> "(?:years? of service|service years?)";
            default -> Arrays.stream(normalizedField.replaceAll("_(weeks|days|months)$", "").split("_"))
                        .map(Pattern::quote).collect(java.util.stream.Collectors.joining("[ _-]+"));
        };
        if (!Pattern.compile("(?i)\\b" + fieldExpression + "\\b").matcher(clause).find()) return false;

        JsonNode value = rule.value();
        if (value.isNumber()) {
            boolean valueFound = false;
            Matcher numbers = Pattern.compile("(?<!\\d)" + NUMBER + "(?!\\d)").matcher(clause);
            while (numbers.find()) {
                if (new java.math.BigDecimal(numbers.group()).compareTo(value.decimalValue()) == 0) {
                    valueFound = true;
                    break;
                }
            }
            if (!valueFound && normalizedField.equals("year")) {
                Matcher ordinalYears = MINIMUM_YEAR.matcher(clause);
                while (ordinalYears.find()) {
                    String ordinal = ordinalYears.group(1);
                    int year = ordinal == null ? Integer.parseInt(ordinalYears.group(2)) : ordinalNumber(ordinal);
                    if (java.math.BigDecimal.valueOf(year).compareTo(value.decimalValue()) == 0) {
                        valueFound = true;
                        break;
                    }
                }
            }
            if (!valueFound) return false;
            return switch (rule.operator()) {
                case ">=" -> Pattern.compile("(?i)\\b(?:requires?|at least|minimum(?: of)?|no less than|"
                        + "greater than or equal to|or more|or above|and above|between)\\b|>=").matcher(clause).find()
                        || isYearRangeClause(normalizedField, clause);
                case "<=" -> Pattern.compile("(?i)\\b(?:at most|not more than|maximum(?: of)?|no more than|"
                        + "less than or equal to|between)\\b|<=").matcher(clause).find()
                        || isYearRangeClause(normalizedField, clause);
                default -> false;
            };
        }
        if (rule.kind() == PolicyRule.Kind.EXCLUSION) {
            return Pattern.compile("(?i)\\b(?:not|no|without|cannot|can't|disqualif\\w*)\\b")
                        .matcher(clause).find();
        }
        if (value.isBoolean()) return value.asBoolean();
        return clause.toLowerCase(Locale.ROOT).contains(value.asText().toLowerCase(Locale.ROOT));
    }

    private boolean isYearRangeClause(String field, String clause) {
        return field.equals("year")
                && Pattern.compile("(?i)\\byear\\s+[0-9]+\\s*(?:to|-)\\s*[0-9]+\\b").matcher(clause).find();
    }

    private void addNumericRules(RetrievedChunk chunk, List<PolicyRule> rules) {
        String text = chunk.text();
        List<FieldMatch> fields = new ArrayList<>();
        Matcher fieldMatcher = NUMERIC_FIELDS.matcher(text);
        while (fieldMatcher.find()) {
            fields.add(new FieldMatch(fieldMatcher.start(), fieldMatcher.end(), fieldMatcher.group()));
        }

        for (int i = 0; i < fields.size(); i++) {
            FieldMatch field = fields.get(i);
            int contextStart = i == 0 ? Math.max(0, field.start() - 50) : fields.get(i - 1).end();
            int contextEnd = i + 1 == fields.size() ? Math.min(text.length(), field.end() + 50)
                    : fields.get(i + 1).start();
            String context = text.substring(contextStart, contextEnd);
            String normalizedField = normalize(field.value());

            Matcher matcher = BETWEEN.matcher(context);
            while (matcher.find()) {
                rules.add(rule(normalizedField, ">=", number(matcher.group(1)),
                        PolicyRule.Kind.REQUIREMENT, chunk));
                rules.add(rule(normalizedField, "<=", number(matcher.group(2)),
                        PolicyRule.Kind.REQUIREMENT, chunk));
            }
            matcher = MINIMUM.matcher(context);
            while (matcher.find()) {
                String value = matcher.group(1) == null ? matcher.group(2) : matcher.group(1);
                rules.add(rule(normalizedField, ">=", number(value), PolicyRule.Kind.REQUIREMENT, chunk));
            }
            matcher = MAXIMUM.matcher(context);
            while (matcher.find()) {
                rules.add(rule(normalizedField, "<=", number(matcher.group(1)),
                        PolicyRule.Kind.REQUIREMENT, chunk));
            }
        }
    }

    private PolicyRule rule(String field, String operator, JsonNode value, PolicyRule.Kind kind, RetrievedChunk chunk) {
        return new PolicyRule(field, operator, value, kind, chunk.filename(), chunk.page());
    }

    private JsonNode number(String value) {
        return mapper.getNodeFactory().numberNode(Double.parseDouble(value));
    }

    private int ordinalNumber(String ordinal) {
        Integer word = ORDINAL_NUMBERS.get(ordinal.toLowerCase(Locale.ROOT));
        return word != null ? word : Integer.parseInt(ordinal.replaceAll("(?i)(st|nd|rd|th)$", ""));
    }

    private boolean isQualitativeStandingField(String field) {
        String normalized = normalize(field);
        return normalized.equals("good_academic_standing") || normalized.equals("academic_standing");
    }

    private List<PolicyRule> deduplicate(List<PolicyRule> rules) {
        return List.copyOf(new LinkedHashSet<>(rules));
    }

    private String normalize(String field) {
        String normalized = field.toLowerCase(Locale.ROOT).replace('_', ' ')
                .replace("grade point average", "gpa")
                .replace("grade average", "gpa")
                .replace("cgpa", "gpa")
                .replace("service years", "years of service");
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

    private record FieldMatch(int start, int end, String value) {}
}
