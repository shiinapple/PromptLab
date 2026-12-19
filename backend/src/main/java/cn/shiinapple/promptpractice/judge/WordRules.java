package cn.shiinapple.promptpractice.judge;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import cn.shiinapple.promptpractice.judge.JudgeService.Check;
import tools.jackson.databind.JsonNode;

/**
 * The plain-text assertions whose parameters are word lists or counts ({@code words}, {@code equals}, {@code max},
 * optional {@code caseInsensitive}). Packs published with these rules are immutable, so the exact semantics of
 * each operation are fixed here: cutting text into sentences, counting characters, matching words in order.
 */
final class WordRules {
    private static final Pattern SENTENCE_END = Pattern.compile("[。！？!?\\n]");
    private static final Pattern WHITESPACE = Pattern.compile("\\s", Pattern.UNICODE_CHARACTER_CLASS);

    private WordRules() {
    }

    static Check check(String id, JsonNode rule, String text) {
        boolean fold = rule.path("caseInsensitive").booleanValue(false);
        List<String> words = new ArrayList<>();
        for (JsonNode word : rule.path("words")) words.add(word.stringValue(""));
        return switch (rule.path("op").stringValue("")) {
            // Publication fixtures only. User submissions never call this verifier.
            case "answer", "owners", "quoteFrom", "checklist", "audience", "allowedWords" ->
                    lesson(id, text, rule, words);
            case "sentenceCount" -> {
                int want = rule.path("equals").intValue();
                int count = (int) SENTENCE_END.splitAsStream(text).filter(part -> !part.isBlank()).count();
                yield count == want ? Check.pass(id, "") : new Check(id, "", "FAIL", "SENTENCE_COUNT", want, count);
            }
            case "maxChars" -> {
                int max = rule.path("max").intValue();
                String compact = WHITESPACE.matcher(text).replaceAll("");
                int count = compact.codePointCount(0, compact.length());
                yield count <= max ? Check.pass(id, "") : new Check(id, "", "FAIL", "MAX_CHARS", max, count);
            }
            case "containsAll" -> {
                String body = fold(text, fold);
                var missing = words.stream().filter(word -> !body.contains(fold(word, fold))).toList();
                yield missing.isEmpty() ? Check.pass(id, "") : missing(id, words, missing);
            }
            case "containsInOrder" -> {
                String body = fold(text, fold);
                int cursor = 0;
                var missing = new ArrayList<String>();
                for (String word : words) {
                    String needle = fold(word, fold);
                    int at = body.indexOf(needle, cursor);
                    if (at < 0) missing.add(word);
                    else cursor = at + needle.length();
                }
                yield missing.isEmpty() ? Check.pass(id, "") : missing(id, words, missing);
            }
            case "linePrefixesInOrder" -> {
                var lines = text.split("\n", -1);
                int last = -1;
                var missing = new ArrayList<String>();
                for (String word : words) {
                    int at = -1;
                    for (int index = last + 1; index < lines.length && at < 0; index++) {
                        if (fold(lines[index].stripLeading(), fold).startsWith(fold(word, fold))) at = index;
                    }
                    if (at < 0) missing.add(word);
                    else last = at;
                }
                yield missing.isEmpty() ? Check.pass(id, "") : missing(id, words, missing);
            }
            case "notContains" -> {
                String body = fold(text, fold);
                var found = words.stream().filter(word -> body.contains(fold(word, fold))).toList();
                yield found.isEmpty() ? Check.pass(id, "")
                        : new Check(id, "", "FAIL", "FORBIDDEN_WORD", List.of(), found);
            }
            case "uniqueLines" -> {
                var lines = text.lines().map(String::strip).filter(line -> !line.isEmpty()).toList();
                if (lines.isEmpty()) yield new Check(id, "", "FAIL", "EMPTY", "at least one line", 0);
                var seen = new LinkedHashSet<String>();
                Set<String> duplicates = new LinkedHashSet<>();
                for (String line : lines) if (!seen.add(line)) duplicates.add(line);
                yield duplicates.isEmpty() ? Check.pass(id, "")
                        : new Check(id, "", "FAIL", "DUPLICATE_LINE", "unique", List.copyOf(duplicates));
            }
            default -> throw new IllegalStateException("Unregistered judge operation");
        };
    }

    private static Check missing(String id, List<String> wanted, List<String> missing) {
        return new Check(id, "", "FAIL", "MISSING_WORD", wanted, missing);
    }

    private static String fold(String text, boolean fold) {
        return fold ? text.toLowerCase(Locale.ROOT) : text;
    }

    private static Check lesson(String id, String text, JsonNode rule, List<String> words) {
        String expected = rule.path("expected").stringValue("");
        var lines = text.lines().map(String::strip).filter(s -> !s.isEmpty()).toList();
        String op = rule.path("op").stringValue();
        boolean ok = switch (op) {
            case "answer" -> {
                var answer = Pattern.compile("<answer>([^<>]*)</answer>").matcher(text);
                yield answer.find() && expected.equals(answer.group(1).strip())
                        && text.indexOf("<answer>") == text.lastIndexOf("<answer>")
                        && text.indexOf("</answer>") == text.lastIndexOf("</answer>");
            }
            case "owners" -> lines.size() == words.size()
                    && words.stream().allMatch(name -> lines.stream().filter(line -> line.contains(name)).count() == 1)
                    && lines.stream().allMatch(line -> words.stream().filter(line::contains).count() == 1
                    && words.stream().filter(line::contains).anyMatch(name ->
                            line.replace(name, "").codePoints().anyMatch(Character::isLetter)));
            case "quoteFrom" -> {
                var quote = Pattern.compile("「([^「」]+)」").matcher(text);
                int count = 0;
                boolean valid = true;
                while (quote.find()) {
                    count++;
                    valid &= !quote.group(1).isBlank() && expected.contains(quote.group(1));
                }
                yield valid && count > 0 && count * 2 == text.chars().filter(c -> c == '「' || c == '」').count();
            }
            case "checklist" -> {
                int first = Math.max(0, lines.size() - words.size());
                var tail = lines.subList(first, lines.size());
                String ending = ".*[：:]\\s*(未)?通过[。.]?";
                yield (first == 0 || !lines.get(first - 1).matches(ending)) && tail.stream().allMatch(s -> s.matches(ending))
                        && words.stream().allMatch(name -> tail.stream().anyMatch(line ->
                        line.replaceFirst("^[\\d.\\s、)）-]+", "").split("[：:]", 2)[0].strip().equals(name)));
            }
            case "audience" -> {
                String[] sections = text.split("顾客版：", -1);
                String[] staff = sections[0].split("店员版：", -1);
                yield sections.length == 2 && !sections[1].isBlank() && staff.length > 1 && !staff[1].isBlank()
                        && words.stream().noneMatch(sections[1]::contains);
            }
            case "allowedWords" -> {
                var tokens = Pattern.compile("[a-z]+|[^a-z\\s.,!?;:\"'()\\-]", Pattern.UNICODE_CHARACTER_CLASS)
                        .matcher(text.toLowerCase(Locale.ROOT));
                var allowed = new java.util.HashSet<>(words);
                boolean valid = tokens.find();
                if (valid) do {
                    valid = allowed.contains(tokens.group());
                } while (valid && tokens.find());
                yield valid;
            }
            default -> throw new IllegalArgumentException(op);
        };
        return ok ? Check.pass(id, "") : new Check(id, "", "FAIL", op, java.util.Map.of(), java.util.Map.of());
    }
}
