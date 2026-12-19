package cn.shiinapple.promptpractice.problem;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import cn.shiinapple.promptpractice.judge.JudgeService;
import cn.shiinapple.promptpractice.judge.Rules;
import org.springframework.core.io.ResourceLoader;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads problem packages from files (the bundled {@code content/problems} or an operator directory) and lints them:
 * structure, translations, templates, schema subset, assertions, references and fixtures. It also computes the content hash.
 * The runtime reads problems from the database through {@link ProblemCatalog}; this class only feeds the importer and tests.
 */
public class ProblemPackages {
    private static final String BUNDLED = "classpath:/content/problems/";
    private static final String SCHEMA_DRAFT = "https://json-schema.org/draft/2020-12/schema";
    private static final Set<String> LOCALES = Set.of("zh-CN", "en");
    private static final Set<String> MESSAGE_ROLES = Set.of("system", "user", "assistant");
    private static final Set<String> OUTPUT_MODES = Set.of("json", "json-lenient", "text");
    private static final Set<String> VERDICTS = Set.of("PASSED", "FORMAT_ERROR", "WRONG_ANSWER");
    private static final Pattern VARIABLE = Pattern.compile("\\{\\{([a-zA-Z][a-zA-Z0-9_]*)}}");
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    /** Where package files come from: a path such as {@code 001/v1/problem.json} maps to its bytes. */
    @FunctionalInterface
    interface Source {
        byte[] read(String path) throws IOException;

        default boolean exists(String path) {
            try {
                read(path);
                return true;
            } catch (IOException missing) {
                return false;
            }
        }
    }

    private final Source source;

    /** Reads the packages bundled with the build. */
    public ProblemPackages(ResourceLoader resources) {
        this(resources, BUNDLED);
    }

    /** Reads packages under {@code root}, a resource location ending in {@code /}. */
    public ProblemPackages(ResourceLoader resources, String root) {
        if (!root.endsWith("/")) throw new IllegalArgumentException("Problem root must end with /");
        this.source = new Source() {
            @Override
            public byte[] read(String path) throws IOException {
                try (var input = resources.getResource(root + path).getInputStream()) {
                    return input.readAllBytes();
                }
            }

            // A resource lookup can answer existence without opening the stream.
            @Override
            public boolean exists(String path) {
                return resources.getResource(root + path).exists();
            }
        };
    }

    private ProblemPackages(Source source) {
        this.source = source;
    }

    /**
     * Lints one version held in memory (an admin draft). Keys are package-relative paths such as
     * {@code problem.json} or {@code cases/case-1.json}; files the package does not use are rejected.
     */
    public static ProblemPack fromFiles(String problemId, int version, Map<String, String> files) {
        String base = problemId + "/v" + version + "/";
        var used = new HashSet<String>();
        var pack = new ProblemPackages(path -> {
            String relative = path.startsWith(base) ? path.substring(base.length()) : path;
            String text = files.get(relative);
            if (text == null) throw new IOException("Missing file");
            used.add(relative);
            return text.getBytes(StandardCharsets.UTF_8);
        }).loadVersion(problemId, version);
        var unused = new TreeMap<>(files);
        unused.keySet().removeAll(used);
        require(unused.isEmpty(), "Unused files: " + String.join(", ", unused.keySet()));
        return pack;
    }

    /** The editable files of a version, pretty-printed; the inverse of {@link #fromFiles}. */
    public static Map<String, String> toFiles(ProblemPack pack) {
        var files = new TreeMap<String, String>();
        files.put("problem.json", pretty(pack.problem()));
        if (pack.schema() != null) files.put("schema.json", pretty(pack.schema()));
        pack.translations().forEach((locale, text) -> files.put("i18n/" + locale + ".json", pretty(text)));
        for (var item : pack.cases()) {
            files.put("cases/" + item.caseId() + ".json", pretty(item.definition()));
            files.put("fixtures/" + item.caseId() + ".json", pretty(item.fixtures()));
        }
        return files;
    }

    private static String pretty(JsonNode node) {
        return JSON.writerWithDefaultPrettyPrinter().writeValueAsString(node) + "\n";
    }

    public List<ProblemPack> loadPublished() {
        return releases().entrySet().stream()
                .map(entry -> loadVersion(entry.getKey(), entry.getValue()))
                .toList();
    }

    public List<ProblemPack> loadReleasedVersions() {
        var releases = releases();
        var hashes = read("hashes.json", new TreeMap<>());
        var packs = new ArrayList<ProblemPack>();
        for (var release : releases.entrySet()) {
            String id = release.getKey();
            var versions = hashes.path(id);
            for (var entry : versions.properties()) {
                int version = Integer.parseInt(entry.getKey());
                if (version > release.getValue()) continue;
                var pack = loadVersion(id, version);
                require(pack.contentHash().equals(entry.getValue().stringValue(null)),
                        "Problem bytes do not match catalog: " + id + "/v" + version);
                packs.add(pack);
            }
            require(packs.stream().anyMatch(pack -> pack.problemId().equals(id) && pack.version() == release.getValue()),
                    "Missing release hash: " + id);
        }
        return List.copyOf(packs);
    }

    public ProblemPack loadPublished(String problemId) {
        return readPublished(problemId, null).pack();
    }

    public PublishedProblem readPublished(String problemId, Integer requestedVersion) {
        Integer publishedVersion = problemId == null ? null : releases().get(problemId);
        if (publishedVersion == null) throw new UnknownProblem(problemId);
        int version = requestedVersion == null ? publishedVersion : requestedVersion;
        if (version > publishedVersion
                || version < publishedVersion && !source.exists(problemId + "/v" + version + "/problem.json")) {
            throw new UnknownProblem(problemId + "/v" + version);
        }
        return new PublishedProblem(loadVersion(problemId, version), publishedVersion);
    }

    public Map<String, Integer> releases() {
        JsonNode manifest = read("releases.json", new TreeMap<>());
        require(manifest.isObject(), "Expected a problem release object");
        Map<String, Integer> releases = new TreeMap<>();
        for (var entry : manifest.properties()) {
            String id = entry.getKey();
            JsonNode release = entry.getValue();
            require(id.matches("[0-9]{3}") && release.isIntegralNumber()
                            && release.canConvertToInt() && release.intValue() > 0,
                    "Invalid release for " + id);
            releases.put(id, release.intValue());
        }
        return releases;
    }

    public ProblemPack loadVersion(String problemId, int version) {
        require(problemId != null && problemId.matches("[0-9]{3}") && version > 0,
                "Invalid problem ID or version");
        Map<String, byte[]> files = new TreeMap<>();
        String base = problemId + "/v" + version + "/";
        JsonNode problem = read(base + "problem.json", files);
        require(problemId.equals(problem.path("problemId").stringValue(null))
                        && problem.path("version").isIntegralNumber()
                        && problem.path("version").canConvertToInt() && version == problem.path("version").intValue(),
                base + "problem.json ID or version does not match the release");

        Map<String, JsonNode> translations = Map.of(
                "zh-CN", read(base + "i18n/zh-CN.json", files),
                "en", read(base + "i18n/en.json", files));
        Set<String> requiredVariables = validateTemplates(base, problem, translations);
        JsonNode output = problem.path("output");
        JsonNode legacyMode = problem.path("outputMode");
        require(output.isMissingNode() || !problem.has("outputMode"), base + "problem.json has two output modes");
        require(output.isMissingNode() || output.isObject() && output.size() == 1
                        && OUTPUT_MODES.contains(output.path("mode").stringValue("")),
                base + "problem.json has an invalid output mode");
        require(!problem.has("outputMode") || legacyMode.isString() && OUTPUT_MODES.contains(legacyMode.stringValue()),
                base + "problem.json has an invalid output mode");
        boolean text = "text".equals(JudgeService.OutputMode.modeName(problem));
        // Text packs may leave out schema.json (the original lesson packs did); then there is no schema at all.
        JsonNode schema = null;
        if (!text || hasFile("schema.json", base)) {
            schema = read(base + "schema.json", files);
            require(SCHEMA_DRAFT.equals(schema.path("$schema").stringValue(null))
                            && (text ? "string" : "object").equals(schema.path("type").stringValue(null)),
                    base + (text ? "schema.json requires a 2020-12 string schema for text output"
                            : "schema.json requires a 2020-12 object schema"));
            validateSchema(schema, base + "schema.json", true);
        }

        JsonNode caseIds = problem.path("caseIds");
        require(caseIds.isArray() && !caseIds.isEmpty(), base + "Expected at least one public case");
        Set<String> seen = new HashSet<>();
        List<ProblemCase> cases = new ArrayList<>();
        for (JsonNode entry : caseIds) {
            String caseId = entry.stringValue(null);
            require(caseId != null && caseId.matches("case-[1-9][0-9]*") && seen.add(caseId),
                    base + "Invalid or duplicate public case ID " + caseId);
            String path = base + "cases/" + caseId + ".json";
            JsonNode definition = read(path, files);
            require(caseId.equals(definition.path("caseId").stringValue(null))
                            && LOCALES.contains(definition.path("inputLocale").stringValue("")),
                    path + " Invalid public case ID or input locale");
            validateCaseVariables(path, definition.path("variables"), requiredVariables);
            JsonNode fixtures = read(base + "fixtures/" + caseId + ".json", files);
            validateExpectations(path + " ", definition.path("assertions"), fixtures, text);
            validateReferences(path + " ", definition.path("references"), text);
            cases.add(new ProblemCase(caseId, definition, fixtures));
        }
        return new ProblemPack(problemId, version, digest(files), problem, translations, schema, List.copyOf(cases));
    }

    private static Set<String> validateTemplates(String base, JsonNode problem, Map<String, JsonNode> translations) {
        JsonNode slots = problem.path("slots");
        require(slots.isObject() && slots.size() == 1, base + "Expected one editable slot");
        String slotName = slots.propertyNames().iterator().next();
        for (var translation : translations.entrySet()) {
            JsonNode text = translation.getValue();
            String location = base + "i18n/" + translation.getKey() + ".json";
            require(nonBlank(text.path("title")) && nonBlank(text.path("description")),
                    location + " Missing title or description");
            JsonNode defaults = text.path("defaultSlots");
            require(defaults.isObject() && defaults.size() == 1 && defaults.has(slotName),
                    location + " Default slots must match problem slots");
        }
        Set<String> required = strings(slots.path(slotName).path("requiredVariables"),
                base + "Invalid requiredVariables for " + slotName);
        for (var translation : translations.entrySet()) {
            String location = base + "i18n/" + translation.getKey() + ".json";
            JsonNode template = translation.getValue().path("defaultSlots").path(slotName);
            require(nonBlank(template), location + " Missing template for " + slotName);
            var matcher = VARIABLE.matcher(template.stringValue());
            Set<String> placeholders = new HashSet<>();
            while (matcher.find()) {
                placeholders.add(matcher.group(1));
            }
            require(placeholders.equals(required), location + " Variable placeholders do not match " + required);
        }

        Set<String> requiredVariables = validateMessages(problem.path("messages"), slotName, base);
        requiredVariables.addAll(required);
        return requiredVariables;
    }

    private static void validateCaseVariables(String path, JsonNode variables, Set<String> requiredVariables) {
        require(variables.isObject() && new HashSet<>(variables.propertyNames()).equals(requiredVariables),
                path + " Case variables do not match required variables " + requiredVariables);
        for (String variable : requiredVariables) {
            require(nonBlank(variables.path(variable)), path + " Missing case variable " + variable);
        }
    }

    private static Set<String> validateMessages(JsonNode messages, String slotName, String base) {
        require(messages.isArray() && !messages.isEmpty(), base + "Missing messages");
        Set<String> variables = new HashSet<>();
        int slotReferences = 0;
        for (int messageIndex = 0; messageIndex < messages.size(); messageIndex++) {
            JsonNode message = messages.path(messageIndex);
            String location = base + "problem.json/messages/" + messageIndex;
            require(MESSAGE_ROLES.contains(message.path("role").stringValue("")), location + " Unknown message role");
            JsonNode parts = message.path("parts");
            require(parts.isArray(), location + " Invalid message parts");
            for (int partIndex = 0; partIndex < parts.size(); partIndex++) {
                JsonNode part = parts.path(partIndex);
                String partLocation = location + "/parts/" + partIndex;
                switch (part.path("type").stringValue("")) {
                    case "fixedText" -> require(part.path("text").isString(), partLocation + " Invalid fixed text");
                    case "caseVariable" -> {
                        JsonNode name = part.path("name");
                        require(nonBlank(name), partLocation + " Invalid case variable name");
                        variables.add(name.stringValue());
                    }
                    case "slot" -> {
                        require(slotName.equals(part.path("name").stringValue(null)), partLocation + " Unknown slot");
                        slotReferences++;
                    }
                    default -> throw new IllegalArgumentException(partLocation + " Unknown message part type");
                }
            }
        }
        require(slotReferences == 1, base + " Expected exactly one reference to slot " + slotName);
        return variables;
    }

    // Validate the supported schema subset before passing it to the judge.
    private static void validateSchema(JsonNode schema, String path, boolean root) {
        require(schema.isObject(), path + " must be a schema object");
        Set<String> keys = new HashSet<>(schema.propertyNames());
        if (root) {
            keys.remove("$schema");
        }
        switch (schema.path("type").stringValue("")) {
            case "object" -> {
                require(keys.equals(Set.of("type", "required", "additionalProperties", "properties"))
                                && schema.path("additionalProperties").isBoolean()
                                && !schema.path("additionalProperties").booleanValue()
                                && schema.path("properties").isObject(),
                        path + " Invalid closed object schema");
                JsonNode properties = schema.path("properties");
                Set<String> required = strings(schema.path("required"), path + " Invalid required fields");
                require(properties.propertyNames().containsAll(required),
                        path + " Required fields must be declared in properties");
                for (var property : properties.properties()) {
                    String name = property.getKey();
                    JsonNode child = property.getValue();
                    if (child.isObject() && child.isEmpty() && !required.contains(name)) {
                        continue;
                    }
                    validateSchema(child, path + "/" + name, false);
                }
            }
            case "array" -> {
                require(keys.contains("items") && Set.of("type", "items", "minItems", "maxItems").containsAll(keys)
                                && bounds(schema, "minItems", "maxItems"),
                        path + " Invalid array schema");
                validateSchema(schema.path("items"), path + "/items", false);
            }
            case "integer", "number", "boolean" -> require(Set.of("type", "enum").containsAll(keys)
                            && validEnum(schema), path + " Invalid scalar schema");
            case "string" -> {
                require(Set.of("type", "pattern", "minLength", "maxLength", "enum").containsAll(keys)
                                && bounds(schema, "minLength", "maxLength") && validEnum(schema)
                                && (!schema.has("pattern") || validPattern(schema.path("pattern"))),
                        path + " Invalid string schema");
            }
            default -> throw new IllegalArgumentException(path + " Unsupported schema type");
        }
    }

    private static void validateExpectations(String base, JsonNode assertions, JsonNode fixtures, boolean text) {
        require(assertions.isArray(), base + "Missing case assertions");
        Set<String> assertionIds = new HashSet<>();
        for (JsonNode assertion : assertions) {
            require(nonBlank(assertion.path("id")) && assertionIds.add(assertion.path("id").stringValue())
                            && (!text || !Set.of("json", "schema").contains(assertion.path("id").stringValue())),
                    base + "Invalid case assertion ID or operation");
            validateAssertion(base + "assertion " + assertion.path("id").stringValue() + ": ", assertion);
            JsonNode label = assertion.path("label");
            require(label.isMissingNode() || label.isObject()
                            && new HashSet<>(label.propertyNames()).equals(LOCALES)
                            && LOCALES.stream().allMatch(locale -> nonBlank(label.path(locale))),
                    base + "Assertion label needs non-blank zh-CN and en text");
        }
        require(fixtures.isArray() && !fixtures.isEmpty(), base + "Missing fixtures");
        Set<String> fixtureIds = new HashSet<>();
        for (JsonNode fixture : fixtures) {
            require(nonBlank(fixture.path("id")) && fixtureIds.add(fixture.path("id").stringValue())
                            && fixture.path("rawOutput").isString()
                            && VERDICTS.contains(fixture.path("verdict").stringValue("")),
                    base + "Invalid fixture ID, raw output or verdict");
            Set<String> failures = strings(fixture.path("failedCheckIds"), base + "Invalid fixture check IDs");
            boolean wrongAnswer = "WRONG_ANSWER".equals(fixture.path("verdict").stringValue());
            require(assertionIds.containsAll(failures) && wrongAnswer == !failures.isEmpty(),
                    base + "Fixture check IDs do not match the verdict or assertions");
        }
    }

    private static void validateAssertion(String base, JsonNode rule) {
        String op = rule.path("op").stringValue("");
        require(Rules.OPERATIONS.contains(op), base + "Invalid case assertion ID or operation");
        require(!rule.has("path") || rule.path("path").isString() && pointer(rule.path("path").stringValue()),
                base + "path must be a JSON Pointer");
        require(!rule.has("weight") || rule.path("weight").isNumber() && rule.path("weight").decimalValue().signum() > 0,
                base + "weight must be a positive number");
        require(!rule.has("dimension") || Set.of("format", "content", "constraints", "accuracy")
                .contains(rule.path("dimension").stringValue("")), base + "Unknown scoring dimension");
        JsonNode normalize = rule.path("normalize");
        require(normalize.isMissingNode() || normalize.isArray()
                        && normalize.valueStream().allMatch(step -> Rules.NORMALIZERS.contains(step.stringValue(""))),
                base + "Unknown normalize step");
        JsonNode expected = rule.path("expected");
        boolean valid = switch (op) {
            case "arraySize" -> expected.isIntegralNumber() && expected.intValue() >= 0;
            case "uniqueBy" -> pointerField(rule, "key");
            case "mapEquals" -> pointerField(rule, "key") && pointerField(rule, "value") && expected.isObject()
                    && !expected.isEmpty();
            case "equals" -> !expected.isMissingNode();
            case "oneOf", "setEquals" -> expected.isArray() && !expected.isEmpty()
                    && (!"setEquals".equals(op) || !rule.has("key") || pointerField(rule, "key"));
            case "contains", "notContains" -> rule.has("words") ? "notContains".equals(op) && wordList(rule)
                    : expected.isString() && !expected.stringValue().isEmpty()
                    || expected.isArray() && !expected.isEmpty()
                    && expected.valueStream().allMatch(item -> item.isString() && !item.stringValue().isEmpty());
            case "containsAll", "containsInOrder", "linePrefixesInOrder" -> wordList(rule);
            case "sentenceCount" -> rule.path("equals").isIntegralNumber() && rule.path("equals").intValue() >= 0;
            case "maxChars" -> rule.path("max").isIntegralNumber() && rule.path("max").intValue() >= 0;
            case "uniqueLines" -> true;
            case "answer", "quoteFrom" -> nonBlank(expected);
            case "owners", "checklist", "audience", "allowedWords" -> wordList(rule);
            case "matches" -> validPattern(rule.path("pattern"));
            case "length" -> Rules.LENGTH_UNITS.contains(rule.path("unit").stringValue("chars"))
                    && (rule.has("min") || rule.has("max")) && bounds(rule, "min", "max");
            case "numberRange" -> (rule.has("min") || rule.has("max"))
                    && (!rule.has("min") || rule.path("min").isNumber())
                    && (!rule.has("max") || rule.path("max").isNumber());
            case "each" -> {
                JsonNode inner = rule.path("rule");
                require(inner.isObject() && !inner.has("id") && !"each".equals(inner.path("op").stringValue("")),
                        base + "each needs one nested rule without id");
                validateAssertion(base + "each: ", inner);
                yield true;
            }
            default -> false;
        };
        require(valid, base + "Invalid fields for " + op);
    }

    private static void validateReferences(String base, JsonNode references, boolean text) {
        if (references.isMissingNode()) return;
        require(references.isArray() && !references.isEmpty(), base + "references must be a non-empty array");
        Set<String> ids = new HashSet<>();
        for (JsonNode reference : references) {
            JsonNode label = reference.path("label");
            require(nonBlank(reference.path("id")) && ids.add(reference.path("id").stringValue())
                            && label.isObject() && new HashSet<>(label.propertyNames()).equals(LOCALES)
                            && LOCALES.stream().allMatch(locale -> nonBlank(label.path(locale)))
                            && nonBlank(reference.path("output")),
                    base + "Reference needs a unique id, zh-CN and en labels and output");
            if (!text) {
                try {
                    JSON.readTree(reference.path("output").stringValue());
                } catch (RuntimeException invalid) {
                    throw new IllegalArgumentException(base + "Reference output must be JSON", invalid);
                }
            }
        }
    }

    private static boolean wordList(JsonNode rule) {
        JsonNode words = rule.path("words");
        return words.isArray() && !words.isEmpty()
                && words.valueStream().allMatch(item -> item.isString() && !item.stringValue().isEmpty())
                && (!rule.has("caseInsensitive") || rule.path("caseInsensitive").isBoolean());
    }

    private boolean hasFile(String path, String base) {
        return source.exists(base + path);
    }

    private static boolean pointerField(JsonNode rule, String field) {
        return rule.path(field).isString() && pointer(rule.path(field).stringValue());
    }

    private static boolean pointer(String value) {
        return value.isEmpty() || value.startsWith("/");
    }

    private static boolean bounds(JsonNode node, String minKey, String maxKey) {
        JsonNode min = node.path(minKey);
        JsonNode max = node.path(maxKey);
        boolean minOk = min.isMissingNode() || min.isIntegralNumber() && min.canConvertToInt() && min.intValue() >= 0;
        boolean maxOk = max.isMissingNode() || max.isIntegralNumber() && max.canConvertToInt() && max.intValue() >= 0;
        return minOk && maxOk && (min.isMissingNode() || max.isMissingNode() || min.intValue() <= max.intValue());
    }

    private static boolean validEnum(JsonNode schema) {
        JsonNode values = schema.path("enum");
        if (values.isMissingNode()) return true;
        String type = schema.path("type").stringValue("");
        return values.isArray() && !values.isEmpty() && values.valueStream().allMatch(value -> switch (type) {
            case "string" -> value.isString();
            case "boolean" -> value.isBoolean();
            case "integer" -> value.isIntegralNumber();
            default -> value.isNumber();
        });
    }

    private static boolean validPattern(JsonNode pattern) {
        if (!pattern.isString() || pattern.stringValue().isEmpty()) return false;
        try {
            java.util.regex.Pattern.compile(pattern.stringValue());
            return true;
        } catch (java.util.regex.PatternSyntaxException invalid) {
            return false;
        }
    }

    private JsonNode read(String path, Map<String, byte[]> files) {
        try {
            byte[] bytes = source.read(path);
            files.put(path, bytes);
            return JSON.readTree(bytes);
        } catch (IOException | RuntimeException error) {
            throw new IllegalArgumentException("Could not load problem resource " + path, error);
        }
    }

    private static Set<String> strings(JsonNode array, String error) {
        require(array.isArray(), error);
        Set<String> values = new HashSet<>();
        for (JsonNode value : array) {
            require(nonBlank(value) && values.add(value.stringValue()), error);
        }
        return values;
    }

    private static boolean nonBlank(JsonNode value) {
        return value.isString() && !value.stringValue().isBlank();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }

    private static String digest(Map<String, byte[]> files) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (var file : files.entrySet()) {
                digest.update((file.getKey() + "\n" + file.getValue().length + "\n").getBytes(StandardCharsets.UTF_8));
                digest.update(file.getValue());
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    public static class UnknownProblem extends IllegalArgumentException {
        UnknownProblem(String id) {
            super("Missing release for " + id);
        }
    }

    public record PublishedProblem(ProblemPack pack, int publishedVersion) {
    }

    public record ProblemCase(String caseId, JsonNode definition, JsonNode fixtures) {
        public JsonNode variables() {
            return definition.path("variables");
        }

        public JsonNode assertions() {
            return definition.path("assertions");
        }
    }

    public record ProblemPack(String problemId, int version, String contentHash, JsonNode problem,
                              Map<String, JsonNode> translations, JsonNode schema, List<ProblemCase> cases) {
        public ProblemCase findCase(String caseId) {
            return cases.stream().filter(item -> item.caseId().equals(caseId)).findFirst().orElse(null);
        }
    }
}
