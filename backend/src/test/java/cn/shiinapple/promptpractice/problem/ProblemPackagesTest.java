package cn.shiinapple.promptpractice.problem;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import cn.shiinapple.promptpractice.judge.JudgeService;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.Resource;

class ProblemPackagesTest {
    private static final String PACK = "classpath:/content/problems/002/v1/";
    private static final String OBJECT_SCHEMA = """
            {
              "$schema":"https://json-schema.org/draft/2020-12/schema",
              "type":"object","additionalProperties":false,"required":%s,"properties":%s
            }
            """;

    @Test
    void preservesThePublished002Version1ContentHash() {
        var pack = new ProblemPackages(new DefaultResourceLoader()).loadVersion("002", 1);

        assertThat(pack.contentHash())
                .isEqualTo("5cfa92e677ba4b90b12493b5a3c920c578b2b116521070721baf604d369f23c8");
    }

    @Test
    void loadsTheOriginalVersionAndCaseFromPackagedResources() {
        var pack = new ProblemPackages(new DefaultResourceLoader()).loadVersion("002", 1);

        assertThat(pack.problemId()).isEqualTo("002");
        assertThat(pack.version()).isEqualTo(1);
        assertThat(pack.cases().getFirst().caseId()).isEqualTo("case-1");
        assertThat(pack.translations()).containsOnlyKeys("zh-CN", "en");
        assertThat(pack.cases().getFirst().variables().path("requirement").stringValue()).contains("5、6、7、11、12、13");
        assertThat(pack.schema().at("/properties/cases/items/properties/length/type").stringValue()).isEqualTo("integer");
        assertThat(pack.cases().getFirst().fixtures()).extracting(fixture -> fixture.path("verdict").stringValue())
                .containsExactly("PASSED", "FORMAT_ERROR", "FORMAT_ERROR", "WRONG_ANSWER");
    }

    @Test
    void rejectsAProblemNotInTheReleaseManifest() {
        var catalog = new ProblemPackages(new DefaultResourceLoader());

        assertThatThrownBy(() -> catalog.loadPublished("099")).isInstanceOf(ProblemPackages.UnknownProblem.class)
                .hasMessageContaining("release for 099");
    }

    @Test
    void readsPreviousVersionsAndRejectsGapsInTheReleaseHistory() {
        var catalog = new ProblemPackages(new DefaultResourceLoader() {
            @Override
            public Resource getResource(String location) {
                if ("classpath:/content/problems/releases.json".equals(location)) {
                    return new ByteArrayResource("{\"002\":3}".getBytes(StandardCharsets.UTF_8));
                }
                if (location.startsWith("classpath:/content/problems/002/v2/")) {
                    return new ByteArrayResource(new byte[0]) {
                        @Override
                        public boolean exists() {
                            return false;
                        }
                    };
                }
                return super.getResource(location);
            }
        });

        var previous = catalog.readPublished("002", 1);
        assertThat(previous.publishedVersion()).isEqualTo(3);
        assertThat(previous.pack().version()).isEqualTo(1);
        assertThatThrownBy(() -> catalog.readPublished("002", 2)).isInstanceOf(ProblemPackages.UnknownProblem.class);
        assertThatThrownBy(() -> catalog.readPublished("002", 4)).isInstanceOf(ProblemPackages.UnknownProblem.class);
    }

    @Test
    void rejectsACaseWithAMissingVariable() {
        var catalog = withReplacement("cases/case-1.json", """
                {"caseId":"case-1","inputLocale":"zh-CN","variables":{}}
                """);

        assertThatThrownBy(() -> catalog.loadVersion("002", 1)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Case variables", "requirement");
    }

    @Test
    void rejectsALocalizedTemplateWithAMissingPlaceholder() {
        var catalog = withReplacement("i18n/en.json", """
                {"title":"Test cases","description":"Generate cases","defaultSlots":{"user":"Generate cases."}}
                """);

        assertThatThrownBy(() -> catalog.loadVersion("002", 1)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("i18n/en.json", "Variable placeholders");
    }

    @Test
    void rejectsAnInvalidNestedSchema() {
        var catalog = withReplacement("schema.json", """
                {
                  "$schema":"https://json-schema.org/draft/2020-12/schema",
                  "type":"object","additionalProperties":false,"required":["cases"],
                  "properties":{"cases":{"type":"array","items":{"type":"bool"}}}
                }
                """);

        assertThatThrownBy(() -> catalog.loadVersion("002", 1)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("schema.json/cases/items", "Unsupported schema type");
    }

    @Test
    void loadsAStructureOnlyCaseWithStringAndOptionalSchemas() {
        var catalog = withReplacements(Map.of(
                "schema.json", OBJECT_SCHEMA.formatted("[\"reply\"]", """
                        {"reply":{"type":"string","pattern":"\\\\S"},
                         "name":{"type":"string"},"in_character":{},
                         "metadata":{"type":"object","required":[],"additionalProperties":false,"properties":{}}}
                        """),
                "cases/case-1.json", """
                        {"caseId":"case-1","inputLocale":"zh-CN","variables":{"requirement":"input"},"assertions":[]}
                        """,
                "fixtures/case-1.json", """
                        [{"id":"valid","rawOutput":"{\\"reply\\":\\"yes\\"}","verdict":"PASSED","failedCheckIds":[]}]
                        """));

        var pack = catalog.loadVersion("002", 1);

        assertThat(pack.cases().getFirst().assertions().isArray()).isTrue();
        assertThat(pack.cases().getFirst().assertions().size()).isZero();
        assertThat(pack.schema().at("/properties/reply/pattern").stringValue()).isEqualTo("\\S");
        assertThat(pack.schema().at("/properties/in_character").isObject()).isTrue();
    }

    private static String caseWithCountLabel(String label) {
        return """
                {"caseId":"case-1","inputLocale":"zh-CN","variables":{"requirement":"input"},"assertions":[
                  {"id":"case-count","op":"arraySize","path":"/cases","expected":6%s},
                  {"id":"unique-lengths","op":"uniqueBy","path":"/cases","key":"/length"},
                  {"id":"boundary-mapping","op":"mapEquals","path":"/cases","key":"/length","value":"/expectedValid",
                   "expected":{"5":false,"6":true,"7":true,"11":true,"12":true,"13":false}}]}
                """.formatted(label);
    }

    @Test
    void usesAnAssertionLabelForEachLocale() {
        var pack = withReplacement("cases/case-1.json",
                caseWithCountLabel(",\"label\":{\"zh-CN\":\"用例数量\",\"en\":\"Case count\"}")).loadVersion("002", 1);
        var assertion = pack.cases().getFirst().assertions().path(0);
        assertThat(CheckLabels.label(assertion, "zh-CN")).isEqualTo("用例数量");
        assertThat(CheckLabels.label(assertion, "en")).isEqualTo("Case count");
        assertThat(CheckLabels.label(pack.cases().getFirst().assertions().path(1), "zh-CN"))
                .isEqualTo("/cases 中 /length 不重复");
    }

    @ParameterizedTest
    @ValueSource(strings = {",\"label\":\"用例数量\"", ",\"label\":{\"zh-CN\":\"用例数量\"}",
            ",\"label\":{\"zh-CN\":\" \",\"en\":\"Case count\"}",
            ",\"label\":{\"zh-CN\":\"用例数量\",\"en\":\"Case count\",\"fr\":\"x\"}"})
    void rejectsIncompleteAssertionLabels(String label) {
        var catalog = withReplacement("cases/case-1.json", caseWithCountLabel(label));

        assertThatThrownBy(() -> catalog.loadVersion("002", 1)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Assertion label");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"id\":\"x\",\"op\":\"script\"}",
            "{\"id\":\"x\",\"op\":\"equals\",\"path\":\"/a\"}",
            "{\"id\":\"x\",\"op\":\"equals\",\"path\":\"a\",\"expected\":1}",
            "{\"id\":\"x\",\"op\":\"oneOf\",\"expected\":[]}",
            "{\"id\":\"x\",\"op\":\"contains\",\"expected\":[1]}",
            "{\"id\":\"x\",\"op\":\"matches\",\"pattern\":\"(\"}",
            "{\"id\":\"x\",\"op\":\"length\",\"unit\":\"pages\",\"max\":1}",
            "{\"id\":\"x\",\"op\":\"length\",\"min\":3,\"max\":1}",
            "{\"id\":\"x\",\"op\":\"numberRange\"}",
            "{\"id\":\"x\",\"op\":\"equals\",\"expected\":1,\"weight\":0}",
            "{\"id\":\"x\",\"op\":\"equals\",\"expected\":1,\"normalize\":[\"stem\"]}",
            "{\"id\":\"x\",\"op\":\"each\",\"rule\":{\"op\":\"each\",\"rule\":{}}}"
    })
    void rejectsInvalidAssertionFields(String assertion) {
        var catalog = withReplacement("cases/case-1.json", """
                {"caseId":"case-1","inputLocale":"zh-CN","variables":{"requirement":"input"},"assertions":[%s]}
                """.formatted(assertion));

        assertThatThrownBy(() -> catalog.loadVersion("002", 1)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("assertion x");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "[]",
            "[{\"id\":\"a\",\"label\":{\"zh-CN\":\"甲\"},\"output\":\"{}\"}]",
            "[{\"id\":\"a\",\"label\":{\"zh-CN\":\"甲\",\"en\":\"A\"},\"output\":\"not json\"}]",
            "[{\"id\":\"a\",\"label\":{\"zh-CN\":\"甲\",\"en\":\"A\"},\"output\":\"{}\"},"
                    + "{\"id\":\"a\",\"label\":{\"zh-CN\":\"乙\",\"en\":\"B\"},\"output\":\"{}\"}]"
    })
    void rejectsInvalidReferenceAnswers(String references) {
        var catalog = withReplacement("cases/case-1.json", caseWithCountLabel("")
                .replace("\"assertions\":[", "\"references\":" + references + ",\"assertions\":["));

        assertThatThrownBy(() -> catalog.loadVersion("002", 1)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("eference");
    }

    @Test
    void acceptsReferenceAnswersForTheCase() {
        var pack = withReplacement("cases/case-1.json", caseWithCountLabel("").replace("\"assertions\":[",
                "\"references\":[{\"id\":\"a\",\"label\":{\"zh-CN\":\"甲\",\"en\":\"A\"},"
                        + "\"output\":\"{\\\"cases\\\":[]}\"}],\"assertions\":[")).loadVersion("002", 1);
        assertThat(pack.cases().getFirst().definition().path("references")).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ",\"assertions\":null", ",\"assertions\":{}"})
    void requiresAnExplicitAssertionsArray(String assertions) {
        var catalog = withReplacement("cases/case-1.json", """
                {"caseId":"case-1","inputLocale":"zh-CN","variables":{"requirement":"input"}%s}
                """.formatted(assertions));

        assertThatThrownBy(() -> catalog.loadVersion("002", 1)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Missing case assertions");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}",
            "{\"type\":\"array\",\"items\":{}}",
            "{\"type\":\"string\",\"minLength\":-1}",
            "{\"type\":\"string\",\"pattern\":\"(\"}",
            "{\"type\":\"string\",\"pattern\":null}",
            "{\"type\":\"string\",\"enum\":[1]}",
            "{\"type\":\"string\",\"$schema\":\"https://json-schema.org/draft/2020-12/schema\"}",
            "{\"type\":[\"string\",\"boolean\"]}",
            "{\"type\":\"object\",\"required\":[],\"additionalProperties\":true,\"properties\":{}}"
    })
    void rejectsUnsupportedSchemasForARequiredProperty(String schema) {
        var catalog = withReplacement("schema.json", OBJECT_SCHEMA.formatted("[\"a\"]", "{\"a\":" + schema + "}"));

        assertThatThrownBy(() -> catalog.loadVersion("002", 1)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("schema.json/a");
    }

    @Test
    void rejectsAnUndeclaredRequiredField() {
        var catalog = withReplacement("schema.json", OBJECT_SCHEMA.formatted("[\"a\"]", "{}"));

        assertThatThrownBy(() -> catalog.loadVersion("002", 1)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Required fields must be declared in properties");
    }

    @Test
    void rejectsAnEmptyRootSchema() {
        var catalog = withReplacement("schema.json", "{}");

        assertThatThrownBy(() -> catalog.loadVersion("002", 1)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("schema.json requires a 2020-12 object schema");
    }

    @Test
    void rejectsASchemaWithARemoteReferenceBeforeCallingTheMock() throws IOException {
        var calls = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            calls.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try {
            var catalog = withReplacement("schema.json", """
                    {
                      "$schema":"https://json-schema.org/draft/2020-12/schema",
                      "type":"object","additionalProperties":false,"required":["cases"],
                      "properties":{"cases":{"type":"array","items":{
                        "type":"boolean","$ref":"http://127.0.0.1:%d/schema"
                      }}}
                    }
                    """.formatted(server.getAddress().getPort()));

            assertThatThrownBy(() -> catalog.loadVersion("002", 1)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("schema.json/cases/items", "Invalid scalar schema");
            assertThat(calls.get()).isZero();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void loadsVariablesFromTheSystemSlotAndFixedUserMessage() {
        var catalog = withReplacements(Map.of(
                "problem.json", problem("""
                        {"system":{"requiredVariables":["persona"]}}
                        """, """
                        [
                          {"role":"system","parts":[{"type":"slot","name":"system"}]},
                          {"role":"user","parts":[{"type":"fixedText","text":"Question: "},
                                                 {"type":"caseVariable","name":"question"}]}
                        ]
                        """),
                "i18n/en.json", systemTranslation(),
                "i18n/zh-CN.json", systemTranslation(),
                "cases/case-1.json", """
                        {"caseId":"case-1","inputLocale":"zh-CN",
                         "variables":{"persona":"守夜人","question":"你是谁？"},
                         "assertions":[{"id":"boundary-mapping","op":"mapEquals","path":"/cases",
                                        "key":"/length","value":"/expectedValid","expected":{"5":false}}]}
                        """));

        var pack = catalog.loadVersion("002", 1);

        assertThat(pack.problem().path("slots").propertyNames()).containsExactly("system");
        assertThat(pack.cases().getFirst().variables().propertyNames())
                .containsExactlyInAnyOrder("persona", "question");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"requirement\":\"input\"}",
            "{\"context\":\"input\"}",
            "{\"requirement\":\"input\",\"context\":\"input\",\"extra\":\"input\"}"
    })
    void rejectsMissingOrExtraVariablesForSlotAndMessage(String variables) {
        var catalog = withReplacements(Map.of(
                "problem.json", problem("""
                        {"user":{"requiredVariables":["requirement"]}}
                        """, """
                        [
                          {"role":"system","parts":[{"type":"caseVariable","name":"context"}]},
                          {"role":"user","parts":[{"type":"slot","name":"user"}]}
                        ]
                        """),
                "cases/case-1.json", """
                        {"caseId":"case-1","inputLocale":"zh-CN","variables":%s}
                        """.formatted(variables)));

        assertThatThrownBy(() -> catalog.loadVersion("002", 1)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Case variables", "requirement", "context");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            [] | Missing messages
            [{"role":"tool","parts":[{"type":"slot","name":"user"}]}] | Unknown message role
            [{"role":"user","parts":[{"type":"text","text":"input"}]}] | Unknown message part type
            [{"role":"user","parts":[{"type":"slot","name":"system"}]}] | Unknown slot
            [{"role":"user","parts":[{"type":"fixedText","text":"input"}]}] | Expected exactly one reference to slot user
            [{"role":"user","parts":[{"type":"slot","name":"user"},{"type":"slot","name":"user"}]}] | Expected exactly one reference to slot user
            [{"role":"user","parts":[{"type":"fixedText","text":null}]}] | Invalid fixed text
            [{"role":"user","parts":[{"type":"caseVariable","name":""}]}] | Invalid case variable name
            [{"role":"user","parts":{}}] | Invalid message parts
            """)
    void rejectsInvalidMessagePlans(String messages, String error) {
        var catalog = withReplacement("problem.json", problem("""
                {"user":{"requiredVariables":["requirement"]}}
                """, messages));

        assertThatThrownBy(() -> catalog.loadVersion("002", 1)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(error);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"user\":{},\"system\":{}}"})
    void requiresExactlyOneEditableSlot(String slots) {
        var catalog = withReplacement("problem.json", problem(slots, "[]"));

        assertThatThrownBy(() -> catalog.loadVersion("002", 1)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Expected one editable slot");
    }

    @Test
    void preservesManifestOrderAndRequiresDistinctCaseIds() {
        var published = new ProblemPackages(new DefaultResourceLoader()).loadPublished("002");
        assertThat(published.version()).isEqualTo(2);
        assertThat(published.cases()).extracting(ProblemPackages.ProblemCase::caseId)
                .containsExactly("case-1", "case-2");
        assertThat(published.findCase("case-2").variables().path("requirement").stringValue())
                .contains("3 至 8", "2、3、4、7、8、9");
        var duplicate = withReplacement("problem.json", problem(
                "{\"user\":{\"requiredVariables\":[\"requirement\"]}}",
                "[{\"role\":\"user\",\"parts\":[{\"type\":\"slot\",\"name\":\"user\"}]}]")
                .replace("[\"case-1\"]", "[\"case-1\",\"case-1\"]"));
        assertThatThrownBy(() -> duplicate.loadVersion("002", 1))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("duplicate public case ID");
    }

    private static final String TEXT_PACK = "classpath:/content/problems/004/v1/";

    @Test
    void loadsALessonTextPackThatDeclaresOutputModeAndHasNoSchema() {
        var pack = new ProblemPackages(new DefaultResourceLoader()).loadVersion("004", 1);

        assertThat(JudgeService.OutputMode.of(pack.problem())).isEqualTo(JudgeService.OutputMode.TEXT);
        assertThat(pack.schema()).isNull();
        assertThat(pack.findCase("case-1").assertions()).extracting(item -> item.path("id").stringValue())
                .containsExactly("one-sentence", "max-40-chars");
        assertThat(pack.contentHash()).isEqualTo(
                new ProblemPackages(new DefaultResourceLoader()).loadReleasedVersions().stream()
                        .filter(item -> item.problemId().equals("004") && item.version() == 1).findFirst().orElseThrow().contentHash());
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"xml\"", "\"\"", "null", "42"})
    void rejectsInvalidOutputModes(String outputMode) throws IOException {
        String problem = textPackFile("problem.json").replace("\"outputMode\": \"text\"", "\"outputMode\": " + outputMode);
        assertThatThrownBy(() -> textPack("problem.json", problem).loadVersion("004", 1))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("invalid output mode");
    }

    @Test
    void rejectsTwoOutputModeDeclarations() throws IOException {
        String problem = textPackFile("problem.json").replace("\"outputMode\": \"text\"",
                "\"outputMode\": \"text\", \"output\": {\"mode\": \"text\"}");
        assertThatThrownBy(() -> textPack("problem.json", problem).loadVersion("004", 1))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("two output modes");
    }

    @Test
    void rejectsAWordListAssertionWithoutWords() throws IOException {
        String assertion = textPackFile("cases/case-1.json").replace("\"equals\": 1", "\"equals\": \"one\"");
        assertThatThrownBy(() -> textPack("cases/case-1.json", assertion).loadVersion("004", 1))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Invalid fields for sentenceCount");
    }

    private static String textPackFile(String path) throws IOException {
        try (var input = new DefaultResourceLoader().getResource(TEXT_PACK + path).getInputStream()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static ProblemPackages textPack(String path, String content) {
        return new ProblemPackages(new DefaultResourceLoader() {
            @Override
            public Resource getResource(String location) {
                return location.equals(TEXT_PACK + path)
                        ? new ByteArrayResource(content.getBytes(StandardCharsets.UTF_8)) : super.getResource(location);
            }
        });
    }

    private static String problem(String slots, String messages) {
        return """
                {"problemId":"002","version":1,"caseIds":["case-1"],"slots":%s,"messages":%s}
                """.formatted(slots, messages);
    }

    private static String systemTranslation() {
        return """
                {"title":"Watcher","description":"Describe the watcher","defaultSlots":{"system":"You are {{persona}}."}}
                """;
    }

    private static ProblemPackages withReplacement(String path, String json) {
        return withReplacements(Map.of(path, json));
    }

    private static ProblemPackages withReplacements(Map<String, String> replacements) {
        return new ProblemPackages(new DefaultResourceLoader() {
            @Override
            public Resource getResource(String location) {
                if (location.startsWith(PACK)) {
                    String json = replacements.get(location.substring(PACK.length()));
                    if (json != null) {
                        return new ByteArrayResource(json.getBytes(StandardCharsets.UTF_8));
                    }
                }
                return super.getResource(location);
            }
        });
    }
}
