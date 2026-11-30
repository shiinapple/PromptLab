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

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class ProblemCatalog {
    private static final String ROOT = "classpath:/content/problems/";
    private static final String SCHEMA_DRAFT = "https://json-schema.org/draft/2020-12/schema";
    private static final Set<String> LOCALES = Set.of("zh-CN", "en");
    private static final Set<String> MESSAGE_ROLES = Set.of("system", "user", "assistant");
    private static final Set<String> JSON_ASSERTIONS = Set.of("arraySize", "uniqueBy", "mapEquals");
    private static final Set<String> TEXT_ASSERTIONS = Set.of("sentenceCount", "maxChars", "containsAll",
            "containsInOrder", "notContains", "uniqueLines", "linePrefixesInOrder");
    private static final Set<String> VERDICTS = Set.of("PASSED", "FORMAT_ERROR", "WRONG_ANSWER");
    private static final Pattern VARIABLE = Pattern.compile("\\{\\{([a-zA-Z][a-zA-Z0-9_]*)}}");
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private final ResourceLoader resources;
    private final ProblemPresentation presentation;

    public ProblemCatalog(ResourceLoader resources) {
        this(resources, null);
    }

    @Autowired
    ProblemCatalog(ResourceLoader resources, ProblemPresentation presentation) {
        this.resources = resources;
        this.presentation = presentation;
    }

    public JsonNode presentation(ProblemPack pack, String locale) {
        return presentation.read(pack, locale);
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
        if (publishedVersion == null) throw new UnknownProblem();
        int version = requestedVersion == null ? publishedVersion : requestedVersion;
        if (version > publishedVersion
                || version < publishedVersion && !resources.getResource(
                        ROOT + problemId + "/v" + version + "/problem.json").exists()) {
            throw new UnknownProblem();
        }
        return new PublishedProblem(loadVersion(problemId, version), publishedVersion);
    }

    private Map<String, Integer> releases() {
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
        String outputMode = problem.has("outputMode") ? problem.path("outputMode").stringValue("") : "json";
        require("json".equals(outputMode) || "text".equals(outputMode),
                base + "problem.json Invalid outputMode");
        boolean textOutput = "text".equals(outputMode);

        Map<String, JsonNode> translations = Map.of(
                "zh-CN", read(base + "i18n/zh-CN.json", files),
                "en", read(base + "i18n/en.json", files));
        Set<String> requiredVariables = validateTemplates(base, problem, translations);
        JsonNode schema = null;
        if (!textOutput) {
            String path = base + "schema.json";
            schema = read(path, files);
            require(SCHEMA_DRAFT.equals(schema.path("$schema").stringValue(null))
                            && "object".equals(schema.path("type").stringValue(null)),
                    path + " requires a 2020-12 object schema");
            validateSchema(schema, path, true);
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
            validateExpectations(path + " ", definition.path("assertions"), fixtures, textOutput);
            cases.add(new ProblemCase(caseId, definition, fixtures));
        }
        return new ProblemPack(problemId, version, digest(files), problem, translations, outputMode, schema,
                List.copyOf(cases));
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

    // Validate the supported schema subset before exposing the rules.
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
                require(keys.equals(Set.of("type", "items")), path + " Invalid array schema");
                validateSchema(schema.path("items"), path + "/items", false);
            }
            case "integer", "boolean" -> require(keys.equals(Set.of("type")), path + " Invalid scalar schema");
            case "string" -> require(keys.equals(Set.of("type"))
                            || keys.equals(Set.of("type", "pattern"))
                            && "\\S".equals(schema.path("pattern").stringValue(null)),
                    path + " Invalid string schema");
            default -> throw new IllegalArgumentException(path + " Unsupported schema type");
        }
    }

    private static void validateExpectations(String base, JsonNode assertions, JsonNode fixtures, boolean textOutput) {
        require(assertions.isArray(), base + "Missing case assertions");
        Set<String> allowedOperations = textOutput ? TEXT_ASSERTIONS : JSON_ASSERTIONS;
        Set<String> assertionIds = new HashSet<>();
        for (JsonNode assertion : assertions) {
            String id = assertion.path("id").stringValue("");
            require(!id.isBlank() && (!textOutput || !("json".equals(id) || "schema".equals(id)))
                            && assertionIds.add(id) && allowedOperations.contains(assertion.path("op").stringValue("")),
                    base + "Invalid case assertion ID or operation");
        }
        require(fixtures.isArray() && !fixtures.isEmpty(), base + "Missing fixtures");
        Set<String> fixtureIds = new HashSet<>();
        for (JsonNode fixture : fixtures) {
            String verdict = fixture.path("verdict").stringValue("");
            require(nonBlank(fixture.path("id")) && fixtureIds.add(fixture.path("id").stringValue())
                            && fixture.path("rawOutput").isString()
                            && VERDICTS.contains(verdict) && (!textOutput || !"FORMAT_ERROR".equals(verdict)),
                    base + "Invalid fixture ID, raw output or verdict");
            Set<String> failures = strings(fixture.path("failedCheckIds"), base + "Invalid fixture check IDs");
            boolean wrongAnswer = "WRONG_ANSWER".equals(verdict);
            require(assertionIds.containsAll(failures) && wrongAnswer == !failures.isEmpty(),
                    base + "Fixture check IDs do not match the verdict or assertions");
        }
    }

    private JsonNode read(String path, Map<String, byte[]> files) {
        try (var input = resources.getResource(ROOT + path).getInputStream()) {
            byte[] bytes = input.readAllBytes();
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
        UnknownProblem() {
            super("Missing problem release");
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
                              Map<String, JsonNode> translations, String outputMode, JsonNode schema,
                              List<ProblemCase> cases) {
        public ProblemCase findCase(String caseId) {
            return cases.stream().filter(item -> item.caseId().equals(caseId)).findFirst().orElse(null);
        }
    }
}
