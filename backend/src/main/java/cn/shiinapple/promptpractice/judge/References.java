package cn.shiinapple.promptpractice.judge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import cn.shiinapple.promptpractice.judge.JudgeService.OutputMode;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reference answers for open-ended cases. Each case may list several acceptable variants; the judge
 * reports how close the output is to each one. The similarity is a learning aid only and never affects
 * the verdict.
 */
public final class References {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern WHITESPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
    // Bigram similarity is quadratic in the worst case only through hashing; cap the compared text anyway.
    private static final int MAX_TEXT = 20_000;

    private References() {
    }

    public record Match(String id, String output, int similarity) {
    }

    public static List<Match> compare(OutputMode mode, String raw, JsonNode value, JsonNode references) {
        if (references == null || !references.isArray() || references.isEmpty()) return List.of();
        var matches = new ArrayList<Match>();
        for (JsonNode reference : references) {
            String output = reference.path("output").stringValue("");
            int similarity;
            if (mode == OutputMode.TEXT) similarity = text(raw, output);
            else similarity = value == null ? 0 : json(value, output);
            matches.add(new Match(reference.path("id").stringValue(""), output, similarity));
        }
        return List.copyOf(matches);
    }

    /** Share of leaf fields (JSON Pointer to value) that appear with the same value in both documents. */
    static int json(JsonNode value, String referenceText) {
        JsonNode reference;
        try {
            reference = JSON.readTree(referenceText);
        } catch (JacksonException invalid) {
            return 0;
        }
        var left = new HashMap<String, String>();
        var right = new HashMap<String, String>();
        leaves(value, "", left);
        leaves(reference, "", right);
        var keys = new HashSet<>(left.keySet());
        keys.addAll(right.keySet());
        if (keys.isEmpty()) return 100;
        long same = keys.stream().filter(key -> left.containsKey(key) && left.get(key).equals(right.get(key))).count();
        return (int) Math.round(100.0 * same / keys.size());
    }

    private static void leaves(JsonNode node, String path, Map<String, String> out) {
        if (node.isObject() && !node.isEmpty()) {
            for (var entry : node.properties()) {
                leaves(entry.getValue(), path + "/" + entry.getKey().replace("~", "~0").replace("/", "~1"), out);
            }
        } else if (node.isArray() && !node.isEmpty()) {
            for (int index = 0; index < node.size(); index++) leaves(node.path(index), path + "/" + index, out);
        } else {
            out.put(path, Rules.canonical(node));
        }
    }

    /** Dice coefficient over character bigrams after case and whitespace folding; works for CJK and Latin text. */
    static int text(String output, String reference) {
        var left = bigrams(fold(output));
        var right = bigrams(fold(reference));
        if (left.isEmpty() && right.isEmpty()) return 100;
        int total = 0;
        int shared = 0;
        var counts = new HashMap<>(right);
        for (var entry : left.entrySet()) {
            int other = counts.getOrDefault(entry.getKey(), 0);
            shared += Math.min(entry.getValue(), other);
        }
        for (int count : left.values()) total += count;
        for (int count : right.values()) total += count;
        return (int) Math.round(200.0 * shared / total);
    }

    private static String fold(String text) {
        String folded = WHITESPACE.matcher(text.strip()).replaceAll(" ").toLowerCase(Locale.ROOT);
        return folded.length() > MAX_TEXT ? folded.substring(0, MAX_TEXT) : folded;
    }

    private static Map<String, Integer> bigrams(String text) {
        var counts = new HashMap<String, Integer>();
        int[] points = text.codePoints().toArray();
        if (points.length == 1) counts.put(new String(points, 0, 1), 1);
        for (int index = 0; index + 1 < points.length; index++) {
            counts.merge(new String(points, index, 2), 1, Integer::sum);
        }
        return counts;
    }
}
