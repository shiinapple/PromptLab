package cn.shiinapple.promptpractice.judge;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import cn.shiinapple.promptpractice.judge.JudgeService.Check;
import tools.jackson.databind.JsonNode;

/**
 * The whitelisted business assertions. Rules come from the trusted problem bank; only the model output
 * is untrusted. Every operation is deterministic and bounded by the output size limit.
 */
public final class Rules {
    public static final Set<String> OPERATIONS = Set.of("arraySize", "uniqueBy", "mapEquals", "equals", "oneOf",
            "setEquals", "contains", "notContains", "matches", "length", "numberRange", "each",
            // Plain-text word-list family used by the lesson packs (parameters: words, caseInsensitive, equals, max).
            "sentenceCount", "maxChars", "containsAll", "containsInOrder", "linePrefixesInOrder", "uniqueLines",
            "answer", "owners", "quoteFrom", "checklist", "audience", "allowedWords");
    public static final Set<String> NORMALIZERS = Set.of("trim", "lowercase", "collapseWhitespace");
    public static final Set<String> LENGTH_UNITS = Set.of("chars", "words", "lines", "items");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
    // Author patterns are trusted, but a careless one could backtrack badly on long output.
    private static final long REGEX_STEPS = 5_000_000L;

    private Rules() {
    }

    public static Check check(JsonNode root, JsonNode rule) {
        try {
            return evaluate(root, rule);
        } catch (RegexBudget budget) {
            return new Check(rule.path("id").stringValue(""), rule.path("path").stringValue(""), "FAIL",
                    "PATTERN_LIMIT", Map.of(), Map.of());
        }
    }

    private static Check evaluate(JsonNode root, JsonNode rule) {
        String id = rule.path("id").stringValue("");
        String path = rule.path("path").stringValue("");
        JsonNode target = root.at(path);
        return switch (rule.path("op").stringValue("")) {
            case "arraySize" -> {
                int size = rule.path("expected").intValue();
                yield target.size() == size ? Check.pass(id, path)
                        : new Check(id, path, "FAIL", "ARRAY_SIZE", size, target.size());
            }
            case "uniqueBy" -> {
                String key = rule.path("key").stringValue("");
                var seen = new java.util.HashSet<String>();
                for (var row : target) seen.add(canonical(row.at(key)));
                yield seen.size() == target.size() ? Check.pass(id, path)
                        : new Check(id, path, "FAIL", "DUPLICATE_KEY", target.size(), seen.size());
            }
            case "mapEquals" -> mapEquals(id, path, target, rule);
            case "equals" -> {
                JsonNode expected = rule.path("expected");
                yield same(normalize(expected, rule), normalize(target, rule)) ? Check.pass(id, path)
                        : new Check(id, path, "FAIL", "NOT_EQUAL", expected, actual(target));
            }
            case "oneOf" -> {
                for (JsonNode option : rule.path("expected")) {
                    if (same(normalize(option, rule), normalize(target, rule))) yield Check.pass(id, path);
                }
                yield new Check(id, path, "FAIL", "NOT_ONE_OF", rule.path("expected"), actual(target));
            }
            case "setEquals" -> setEquals(id, path, target, rule);
            case "sentenceCount", "maxChars", "containsAll", "containsInOrder", "linePrefixesInOrder", "uniqueLines",
            "answer", "owners", "quoteFrom", "checklist", "audience", "allowedWords" ->
                    WordRules.check(id, rule, textOf(target));
            case "contains", "notContains" -> {
                // Lesson packs spell the forbidden words as a "words" list instead of "expected".
                if (rule.has("words")) yield WordRules.check(id, rule, textOf(target));
                boolean wanted = "contains".equals(rule.path("op").stringValue());
                String text = normalizeText(textOf(target), rule);
                var offending = new ArrayList<String>();
                JsonNode expected = rule.path("expected");
                for (JsonNode piece : expected.isArray() ? expected : List.of(expected)) {
                    boolean found = text.contains(normalizeText(piece.stringValue(""), rule));
                    if (found != wanted) offending.add(piece.stringValue(""));
                }
                yield offending.isEmpty() ? Check.pass(id, path) : wanted
                        ? new Check(id, path, "FAIL", "MISSING_TEXT", offending, Map.of())
                        : new Check(id, path, "FAIL", "FORBIDDEN_TEXT", Map.of(), offending);
            }
            case "matches" -> {
                String pattern = rule.path("pattern").stringValue("");
                yield target.isString() && matchesFully(pattern, normalizeText(target.stringValue(), rule))
                        ? Check.pass(id, path) : new Check(id, path, "FAIL", "PATTERN", pattern, Map.of());
            }
            case "length" -> {
                String unit = rule.path("unit").stringValue("chars");
                int size = measure(target, unit);
                Integer min = rule.has("min") ? rule.path("min").intValue() : null;
                Integer max = rule.has("max") ? rule.path("max").intValue() : null;
                if (size >= 0 && (min == null || size >= min) && (max == null || size <= max)) {
                    yield Check.pass(id, path);
                }
                var expected = new LinkedHashMap<String, Object>();
                expected.put("unit", unit);
                if (min != null) expected.put("min", min);
                if (max != null) expected.put("max", max);
                yield new Check(id, path, "FAIL", "LENGTH", expected, size < 0 ? actual(target) : size);
            }
            case "numberRange" -> {
                var expected = new LinkedHashMap<String, Object>();
                if (rule.has("min")) expected.put("min", rule.path("min").decimalValue());
                if (rule.has("max")) expected.put("max", rule.path("max").decimalValue());
                boolean ok = target.isNumber()
                        && (!rule.has("min") || target.decimalValue().compareTo(rule.path("min").decimalValue()) >= 0)
                        && (!rule.has("max") || target.decimalValue().compareTo(rule.path("max").decimalValue()) <= 0);
                yield ok ? Check.pass(id, path) : new Check(id, path, "FAIL", "RANGE", expected, actual(target));
            }
            case "each" -> {
                JsonNode inner = rule.path("rule");
                if (!target.isArray()) yield new Check(id, path, "FAIL", "TYPE", "array", actual(target));
                for (int index = 0; index < target.size(); index++) {
                    Check item = evaluate(target.path(index), inner);
                    if (!"PASS".equals(item.status())) {
                        yield new Check(id, path + "/" + index + item.path(), "FAIL", item.code(),
                                item.expected(), item.actual());
                    }
                }
                yield Check.pass(id, path);
            }
            default -> throw new IllegalStateException("Unregistered judge operation");
        };
    }

    private static Check mapEquals(String id, String path, JsonNode rows, JsonNode rule) {
        String key = rule.path("key").stringValue("");
        String value = rule.path("value").stringValue("");
        var actual = new HashMap<String, JsonNode>();
        for (var row : rows) {
            actual.put(keyOf(row.at(key)), row.at(value));
        }
        var expected = new LinkedHashMap<String, Object>();
        var observed = new LinkedHashMap<String, Object>();
        int extra = actual.size();
        for (var entry : rule.path("expected").properties()) {
            JsonNode got = actual.get(keyOf(entry.getKey()));
            if (got != null) extra--;
            if (got == null || !same(entry.getValue(), got)) {
                expected.put(entry.getKey(), entry.getValue());
                observed.put(entry.getKey(), got == null || got.isMissingNode() ? null : got);
            }
        }
        return expected.isEmpty() && extra == 0 ? Check.pass(id, path)
                : new Check(id, path, "FAIL", "BOUNDARY_MAPPING",
                        Map.of("boundaries", expected, "unexpectedCount", 0),
                        Map.of("boundaries", observed, "unexpectedCount", extra));
    }

    private static Check setEquals(String id, String path, JsonNode rows, JsonNode rule) {
        String key = rule.path("key").stringValue("");
        var remaining = new TreeMap<String, Integer>();
        var display = new HashMap<String, JsonNode>();
        for (JsonNode item : rule.path("expected")) {
            String canonical = canonical(normalize(item, rule));
            remaining.merge(canonical, 1, Integer::sum);
            display.put(canonical, item);
        }
        var unexpected = new ArrayList<JsonNode>();
        if (rows.isArray()) {
            for (JsonNode row : rows) {
                JsonNode item = row.at(key);
                String canonical = canonical(normalize(item, rule));
                Integer left = remaining.get(canonical);
                if (left == null) unexpected.add(item);
                else if (left == 1) remaining.remove(canonical);
                else remaining.put(canonical, left - 1);
            }
        }
        var missing = new ArrayList<JsonNode>();
        remaining.forEach((canonical, count) -> {
            for (int index = 0; index < count; index++) missing.add(display.get(canonical));
        });
        return rows.isArray() && missing.isEmpty() && unexpected.isEmpty() ? Check.pass(id, path)
                : new Check(id, path, "FAIL", "SET_MISMATCH", Map.of("missing", missing), Map.of("unexpected", unexpected));
    }

    private static int measure(JsonNode target, String unit) {
        if ("items".equals(unit)) return target.isArray() ? target.size() : -1;
        if (!target.isString()) return -1;
        String text = target.stringValue();
        return switch (unit) {
            case "words" -> {
                String trimmed = text.strip();
                yield trimmed.isEmpty() ? 0 : WHITESPACE.split(trimmed).length;
            }
            case "lines" -> text.isEmpty() ? 0 : (int) text.lines().count();
            default -> text.codePointCount(0, text.length());
        };
    }

    /** Numbers compare by value (1 == 1.0); everything else compares structurally. */
    public static boolean same(JsonNode left, JsonNode right) {
        return canonical(left).equals(canonical(right));
    }

    static String canonical(JsonNode node) {
        if (node == null || node.isMissingNode()) return "<missing>";
        if (node.isNumber()) return "n:" + node.decimalValue().stripTrailingZeros().toPlainString();
        if (node.isString()) return "s:" + node.stringValue();
        if (node.isArray()) {
            var parts = new ArrayList<String>();
            for (JsonNode item : node) parts.add(canonical(item));
            return "a:" + parts;
        }
        if (node.isObject()) {
            var parts = new TreeMap<String, String>();
            for (var entry : node.properties()) parts.put(entry.getKey(), canonical(entry.getValue()));
            return "o:" + parts;
        }
        return "v:" + node;
    }

    // Map keys come from object property names, so numbers like 5 and 5.0 must agree.
    private static String keyOf(JsonNode node) {
        if (node.isNumber()) return node.decimalValue().stripTrailingZeros().toPlainString();
        return node.isString() ? node.stringValue() : canonical(node);
    }

    private static String keyOf(String text) {
        try {
            return new BigDecimal(text).stripTrailingZeros().toPlainString();
        } catch (NumberFormatException notNumber) {
            return text;
        }
    }

    private static Object actual(JsonNode target) {
        return target.isMissingNode() ? Map.of() : target;
    }

    private static String textOf(JsonNode target) {
        return target.isString() ? target.stringValue() : target.isMissingNode() ? "" : target.toString();
    }

    private static JsonNode normalize(JsonNode node, JsonNode rule) {
        if (!node.isString() || !rule.has("normalize")) return node;
        return tools.jackson.databind.node.StringNode.valueOf(normalizeText(node.stringValue(), rule));
    }

    static String normalizeText(String text, JsonNode rule) {
        for (JsonNode step : rule.path("normalize")) {
            text = switch (step.stringValue("")) {
                case "trim" -> text.strip();
                case "lowercase" -> text.toLowerCase(Locale.ROOT);
                case "collapseWhitespace" -> WHITESPACE.matcher(text.strip()).replaceAll(" ");
                default -> text;
            };
        }
        return text;
    }

    static boolean find(String pattern, String text) {
        return Pattern.compile(pattern).matcher(new Bounded(text, REGEX_STEPS)).find();
    }

    private static boolean matchesFully(String pattern, String text) {
        return matchesFully(pattern, text, REGEX_STEPS);
    }

    static boolean matchesFully(String pattern, String text, long budget) {
        return Pattern.compile(pattern).matcher(new Bounded(text, budget)).matches();
    }

    /** Aborts pathological backtracking by counting character reads. */
    private static final class Bounded implements CharSequence {
        private final CharSequence text;
        private final long[] steps;
        private final long budget;

        Bounded(CharSequence text, long budget) {
            this(text, new long[1], budget);
        }

        private Bounded(CharSequence text, long[] steps, long budget) {
            this.text = text;
            this.steps = steps;
            this.budget = budget;
        }

        @Override
        public char charAt(int index) {
            if (++steps[0] > budget) throw new RegexBudget();
            return text.charAt(index);
        }

        @Override
        public int length() {
            return text.length();
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return new Bounded(text.subSequence(start, end), steps, budget);
        }

        @Override
        public String toString() {
            return text.toString();
        }
    }

    /** Thrown when a pattern exceeds its step budget; the judge reports it as a failed check. */
    public static final class RegexBudget extends RuntimeException {
        RegexBudget() {
            super(null, null, false, false);
        }
    }

}
