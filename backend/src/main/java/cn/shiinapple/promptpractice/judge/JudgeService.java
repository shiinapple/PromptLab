package cn.shiinapple.promptpractice.judge;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;
import tools.jackson.databind.node.StringNode;

/**
 * Grades one complete model output against a case: parse according to the output mode, validate the schema subset,
 * then run the whitelisted assertions ({@link Rules}), compute the weighted score and compare with reference answers
 * ({@link References}). Pure computation: no database or network access.
 */
@Service
public class JudgeService {
    public static final int MAX_OUTPUT_BYTES = 256 * 1024;
    private static final int MAX_NUMBER_LENGTH = 128;
    // One Markdown code fence around the whole answer, optionally tagged json; only in json-lenient mode.
    private static final Pattern FENCE = Pattern.compile("\\s*```(?:json)?[ \\t]*\\r?\\n(.*?)\\r?\\n?```\\s*",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern NON_WHITESPACE = Pattern.compile("\\S", Pattern.UNICODE_CHARACTER_CLASS);
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
                    .streamReadConstraints(StreamReadConstraints.builder()
                            .maxNestingDepth(64).maxNumberLength(MAX_NUMBER_LENGTH)
                            .maxStringLength(MAX_OUTPUT_BYTES).maxNameLength(MAX_OUTPUT_BYTES).build())
                    .build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    /** Judges with the default strict JSON output mode and no reference answers. */
    public Result judge(String raw, JsonNode schema, JsonNode assertions) {
        return judge(raw, OutputMode.JSON, schema, assertions, MissingNode.getInstance());
    }

    public Result judge(String raw, OutputMode mode, JsonNode schema, JsonNode assertions, JsonNode references) {
        Result result = grade(raw, mode, schema, assertions);
        return new Result(result.verdict(), result.checks(), result.score(),
                References.compare(mode, raw, result.value(), references), null);
    }

    private Result grade(String raw, OutputMode mode, JsonNode schema, JsonNode assertions) {
        if (raw.length() > MAX_OUTPUT_BYTES || raw.getBytes(StandardCharsets.UTF_8).length > MAX_OUTPUT_BYTES) {
            throw new OutputLimit();
        }

        var checks = new ArrayList<Check>();
        if (mode == OutputMode.TEXT) {
            JsonNode text = StringNode.valueOf(raw);
            return afterParse(text, schema, assertions, checks);
        }
        String body = raw;
        if (mode == OutputMode.JSON_LENIENT) {
            var fence = FENCE.matcher(raw);
            if (fence.matches()) {
                body = fence.group(1);
                checks.add(new Check("format", "", "WARN", "FENCE_STRIPPED", Map.of(), Map.of()));
            }
        }
        JsonNode value;
        try {
            try (var parser = JSON.createParser(body)) {
                for (var token = parser.nextToken(); token != null; token = parser.nextToken()) {
                    if (token.isNumeric() && parser.getTextLength() > MAX_NUMBER_LENGTH) {
                        throw new OutputLimit();
                    }
                }
            }
            value = JSON.readTree(body);
        } catch (StreamConstraintsException exception) {
            throw new OutputLimit();
        } catch (JacksonException exception) {
            var location = exception.getLocation();
            checks.add(new Check("json", "", "FAIL",
                    "INVALID_JSON", Map.of(), location == null ? Map.of() :
                    Map.of("line", location.getLineNr(), "column", location.getColumnNr())));
            return new Result("FORMAT_ERROR", List.copyOf(checks), 0, List.of(), null);
        }
        checks.add(Check.pass("json", ""));
        return afterParse(value, schema, assertions, checks);
    }

    private static Result afterParse(JsonNode value, JsonNode schema, JsonNode assertions, List<Check> checks) {
        // Text packs without schema.json have nothing to validate.
        if (schema != null) {
            var violation = validate(value, schema, "");
            if (violation != null) {
                checks.add(violation);
                return new Result("FORMAT_ERROR", List.copyOf(checks), 0, List.of(), value);
            }
            checks.add(Check.pass("schema", ""));
        }

        BigDecimal total = BigDecimal.ZERO;
        BigDecimal passed = BigDecimal.ZERO;
        boolean allPassed = true;
        for (var assertion : assertions) {
            Check check = Rules.check(value, assertion);
            checks.add(check);
            BigDecimal weight = assertion.path("weight").isNumber() ? assertion.path("weight").decimalValue() : BigDecimal.ONE;
            total = total.add(weight);
            if ("PASS".equals(check.status())) passed = passed.add(weight);
            else allPassed = false;
        }
        int score = total.signum() == 0 ? 100 : passed.multiply(BigDecimal.valueOf(100))
                .divide(total, 0, java.math.RoundingMode.HALF_UP).intValue();
        return new Result(allPassed ? "PASSED" : "WRONG_ANSWER", List.copyOf(checks), score, List.of(), value);
    }

    // ProblemCatalog accepts an empty schema only for optional object properties.
    private static Check validate(JsonNode value, JsonNode schema, String path) {
        if (schema.isObject() && schema.isEmpty()) {
            return null;
        }
        String type = schema.path("type").stringValue();
        boolean validType = switch (type) {
            case "object" -> value.isObject();
            case "array" -> value.isArray();
            case "integer" -> value.isIntegralNumber() || value.isBigDecimal() && isWhole(value.decimalValue());
            case "number" -> value.isNumber();
            case "boolean" -> value.isBoolean();
            case "string" -> value.isString();
            default -> throw new IllegalStateException("Unregistered schema type");
        };
        if (!validType) {
            return new Check("schema", path, "FAIL", "TYPE", type, value.getNodeType().name());
        }
        if (schema.has("enum")) {
            boolean listed = false;
            for (JsonNode option : schema.path("enum")) {
                if (Rules.same(option, value)) listed = true;
            }
            if (!listed) return new Check("schema", path, "FAIL", "ENUM", schema.path("enum"), value);
        }
        if (value.isString()) {
            String pattern = schema.path("pattern").stringValue(null);
            if ("\\S".equals(pattern) && !NON_WHITESPACE.matcher(value.stringValue()).find()) {
                return new Check("schema", path, "FAIL", "BLANK", NON_WHITESPACE.pattern(), Map.of());
            }
            if (pattern != null && !"\\S".equals(pattern)) {
                boolean found;
                try {
                    found = Rules.find(pattern, value.stringValue());
                } catch (Rules.RegexBudget budget) {
                    return new Check("schema", path, "FAIL", "PATTERN_LIMIT", pattern, Map.of());
                }
                if (!found) return new Check("schema", path, "FAIL", "PATTERN", pattern, Map.of());
            }
            int length = value.stringValue().codePointCount(0, value.stringValue().length());
            Check bounds = bounds(schema, "minLength", "maxLength", length, path, "LENGTH");
            if (bounds != null) return bounds;
        }
        if (value.isArray()) {
            Check bounds = bounds(schema, "minItems", "maxItems", value.size(), path, "ITEMS");
            if (bounds != null) return bounds;
        }
        if (value.isObject()) {
            var properties = schema.path("properties");
            var required = new HashSet<String>();
            for (var keyNode : schema.path("required")) {
                required.add(keyNode.stringValue());
            }
            for (var property : properties.properties()) {
                String key = property.getKey();
                if (!value.has(key)) {
                    if (required.contains(key)) {
                        return new Check("schema", path + "/" + key, "FAIL", "REQUIRED", key, Map.of());
                    }
                    continue;
                }
                Check child = validate(value.path(key), property.getValue(), path + "/" + key);
                if (child != null) return child;
            }
            if (!properties.propertyNames().containsAll(value.propertyNames())) {
                return new Check("schema", path, "FAIL", "EXTRA_FIELD", properties.propertyNames(), value.size());
            }
        }
        if (value.isArray()) {
            for (int index = 0; index < value.size(); index++) {
                Check child = validate(value.path(index), schema.path("items"), path + "/" + index);
                if (child != null) return child;
            }
        }
        return null;
    }

    private static boolean isWhole(BigDecimal number) {
        return number.scale() <= 0 || number.stripTrailingZeros().scale() <= 0;
    }

    private static Check bounds(JsonNode schema, String minKey, String maxKey, int actual, String path, String code) {
        Integer min = schema.has(minKey) ? schema.path(minKey).intValue() : null;
        Integer max = schema.has(maxKey) ? schema.path(maxKey).intValue() : null;
        if (min != null && actual < min || max != null && actual > max) {
            var expected = new LinkedHashMap<String, Integer>();
            if (min != null) expected.put("min", min);
            if (max != null) expected.put("max", max);
            return new Check("schema", path, "FAIL", code, expected, actual);
        }
        return null;
    }

    /**
     * {@code value} is the parsed output used for reference comparison; it is not part of the API.
     */
    public record Result(String verdict, List<Check> checks, int score, List<References.Match> references,
                         JsonNode value) {
        public Result(String verdict, List<Check> checks) {
            this(verdict, checks, "PASSED".equals(verdict) ? 100 : 0, List.of(), null);
        }
    }

    public enum OutputMode {
        JSON, JSON_LENIENT, TEXT;

        /** The declared mode: {@code outputMode} (original lesson packs) or {@code output.mode}; JSON when absent. */
        public static String modeName(JsonNode problem) {
            return problem.has("outputMode") ? problem.path("outputMode").stringValue("")
                    : problem.path("output").path("mode").stringValue("json");
        }

        public static OutputMode of(JsonNode problem) {
            return switch (modeName(problem)) {
                case "json" -> JSON;
                case "json-lenient" -> JSON_LENIENT;
                case "text" -> TEXT;
                default -> throw new IllegalStateException("Unregistered output mode");
            };
        }
    }

    public record Check(String id, String path, String status, String code, Object expected, Object actual) {
        public static Check pass(String id, String path) {
            return new Check(id, path, "PASS", "", Map.of(), Map.of());
        }
    }

    public static class OutputLimit extends RuntimeException {
    }
}
