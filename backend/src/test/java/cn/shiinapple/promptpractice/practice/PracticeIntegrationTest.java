package cn.shiinapple.promptpractice.practice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;

import cn.shiinapple.promptpractice.problem.ProblemCatalog;
import tools.jackson.databind.JsonNode;

@ActiveProfiles("local-practice")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PracticeIntegrationTest {
    @TempDir
    static Path directory;
    @LocalServerPort
    int port;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    DataSource data;
    @Autowired
    PlatformTransactionManager transactionManager;
    @MockitoSpyBean
    ProblemCatalog catalog;

    private final HttpClient client = HttpClient.newHttpClient();
    private String token;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("prompt-practice.database.path", () -> directory.resolve("practice.sqlite3").toString());
    }

    @BeforeEach
    void session() throws Exception {
        token = get("/api/practice/session").body().path("token").stringValue();
    }

    @Test
    void readsBothLocalesWithRulesAndRetainsExactRunState() throws Exception {
        var english = get("/api/problems/002?locale=en").body();
        var chinese = get("/api/problems/002").body();
        assertThat(english.path("title").stringValue()).isEqualTo("Requirements to Test Cases");
        assertThat(chinese.path("locale").stringValue()).isEqualTo("zh-CN");
        assertThat(english.at("/cases/0/variables")).isEqualTo(chinese.at("/cases/0/variables"));
        assertRulesMatchPack(english, "002", 2);
        assertRulesMatchPack(chinese, "002", 2);
        assertThat(get("/api/problems").body().at("/items/1/problemId").stringValue()).isEqualTo("002");
        assertThat(get("/api/problems").body()).isEqualTo(get("/api/problems?locale=zh-CN").body());
        String key = UUID.randomUUID().toString();
        var original = create(key, "查看：{{requirement}}");
        assertThat(original.status()).isEqualTo(201);
        String id = id(original);
        assertThat(original.location()).isEqualTo("/api/runs/" + id);
        var replay = create(key, "查看：{{requirement}}");
        assertThat(replay.status()).isEqualTo(200);
        assertThat(replay.body()).isEqualTo(original.body());
        assertThat(create(key, "另一个 Prompt {{requirement}}").body().path("code").stringValue())
                .isEqualTo("IDEMPOTENCY_CONFLICT");
        var next = create(UUID.randomUUID().toString(), "另一个 Prompt {{requirement}}");
        assertThat(id(next)).isNotEqualTo(id);

        String raw = " \r\n" + catalog.loadPublished("002").findCase("case-1").fixtures().path(0).path("rawOutput").stringValue() + "\t\n";
        var result = complete(id, raw);
        assertThat(result.status()).isEqualTo(200);
        assertThat(result.body().path("verdict").stringValue()).isEqualTo("PASSED");
        assertThat(result.body().path("judgedBy").stringValue()).isEqualTo("client");
        var hashes = PracticeRuns.JSON.readTree(Files.readString(Path.of("../content/problems/hashes.json")));
        var persisted = jdbc.sql("SELECT judged_by, rules_hash, raw_output FROM runs WHERE id = ?")
                .param(id).query().singleRow();
        assertThat(persisted).containsEntry("judged_by", "client")
                .containsEntry("rules_hash", hashes.at("/002/2").stringValue())
                .containsEntry("raw_output", raw);
        assertThat(complete(id, raw).body()).isEqualTo(result.body());
        assertThat(complete(id, raw.strip()).status()).isEqualTo(409);
        var reloaded = get("/api/runs/" + id).body();
        assertThat(reloaded.path("rawOutput").stringValue()).isEqualTo(raw);
        assertThat(reloaded.path("messages")).isEqualTo(original.body().path("messages"));
        assertThat(next.body().path("messages")).isNotEqualTo(reloaded.path("messages"));
    }

    @Test
    void rejectsInvalidLocalesOnBothProblemEndpoints() throws Exception {
        for (String path : List.of("/api/problems", "/api/problems/002")) {
            for (String locale : List.of("", "fr", "EN", "%20en")) {
                String url = path + "?locale=" + locale;
                var response = get(url);
                assertThat(response.status()).as(url).isEqualTo(400);
                assertThat(response.body().path("code").stringValue()).as(url).isEqualTo("INVALID_LOCALE");
            }
        }
    }

    @Test
    void validatesLocaleWhenNoProblemsArePublished() throws Exception {
        doReturn(List.of()).when(catalog).loadPublished();
        var response = get("/api/problems");
        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body().path("items").isArray()).isTrue();
        assertThat(response.body().path("items")).isEmpty();

        for (String locale : List.of("", "fr")) {
            String url = "/api/problems?locale=" + locale;
            var invalid = get(url);
            assertThat(invalid.status()).as(url).isEqualTo(400);
            assertThat(invalid.body().path("code").stringValue()).as(url).isEqualTo("INVALID_LOCALE");
        }
    }

    @Test
    void listsPublishedProblemsAndStoresSample001ClientJudgements() throws Exception {
        var items = get("/api/problems?locale=en").body().path("items");
        // 发布清单：001、002、004–016 共 15 个题目（课程题包 005–016 已加入）。
        assertThat(items).hasSize(15);
        assertThat(items.get(2).path("problemId").stringValue()).isEqualTo("004");
        assertThat(items.get(0).path("problemId").stringValue()).isEqualTo("001");
        assertThat(items.get(0).path("title").stringValue()).isEqualTo("The Night Watcher of Moon Harbor");
        assertThat(items.get(0).path("difficulty").stringValue()).isEqualTo("beginner");
        assertThat(get("/api/problems/001").body().at("/cases/0/grading").stringValue()).isEqualTo("STRUCTURE_ONLY");
        assertThat(get("/api/problems/002").body().at("/cases/0/grading").stringValue()).isEqualTo("RULES");
        for (String unknown : new String[]{"999", "invalid"}) { // 009 起已是发布题目，改用未发布的题号
            var missing = get("/api/problems/" + unknown);
            assertThat(missing.status()).isEqualTo(404);
            assertThat(missing.body().path("code").stringValue()).isEqualTo("RESOURCE_NOT_FOUND");
            var intent = new java.util.HashMap<>(createBody("{{requirement}}"));
            intent.put("problemId", unknown);
            assertThat(post("/api/runs", intent, UUID.randomUUID().toString(), token).status()).isEqualTo(404);
        }
        var pack = catalog.loadPublished("001");
        for (var fixture : pack.cases().getFirst().fixtures()) {
            var intent = new java.util.HashMap<>(createBody("{{requirement}}"));
            intent.put("problemId", "001");
            intent.put("version", 1);
            intent.put("slots", Map.of("system", "你是艾琳。"));
            var created = post("/api/runs", intent, UUID.randomUUID().toString(), token);
            assertThat(created.status()).isEqualTo(201);
            assertThat(created.body().at("/messages/0/role").stringValue()).isEqualTo("system");
            assertThat(created.body().at("/messages/0/content").stringValue()).isEqualTo("你是艾琳。");
            assertThat(created.body().at("/messages/1/content")).isEqualTo(pack.cases().getFirst().variables().path("question"));
            Object grade = switch (fixture.path("id").stringValue()) {
                case "plain-text" -> judgement("FORMAT_ERROR", List.of(check("json", "FAIL")));
                case "missing-reply" -> judgement("FORMAT_ERROR", List.of(check("json", "PASS"),
                        Map.of("id", "schema", "status", "FAIL", "path", "/reply", "code", "REQUIRED")));
                case "wrong-type", "blank-reply", "unknown-field" ->
                        judgement("FORMAT_ERROR", List.of(check("json", "PASS"), check("schema", "FAIL")));
                default -> passed();
            };
            var result = complete(id(created), fixture.path("rawOutput").stringValue(), grade);
            assertThat(result.status()).isEqualTo(200);
            assertThat(result.body().path("verdict")).as(fixture.path("id").stringValue())
                    .isEqualTo(fixture.path("verdict"));
            if ("missing-reply".equals(fixture.path("id").stringValue())) {
                assertThat(result.body().at("/checks/1/path").stringValue()).isEqualTo("/reply");
                assertThat(result.body().at("/checks/1/code").stringValue()).isEqualTo("REQUIRED");
            }
        }
    }

    @Test
    void exposesPublishedVersionAndChecksRequestedVersions() throws Exception {
        var current = get("/api/problems/002");
        assertThat(current.body().path("publishedVersion").intValue())
                .isEqualTo(current.body().path("version").intValue());
        assertThat(get("/api/problems/002?version=" + current.body().path("version").intValue()).body())
                .isEqualTo(current.body());
        for (String version : new String[]{"3", "2147483648"}) {
            var missing = get("/api/problems/002?version=" + version);
            assertThat(missing.status()).isEqualTo(404);
            assertThat(missing.body().path("code").stringValue()).isEqualTo("RESOURCE_NOT_FOUND");
        }
        for (String version : new String[]{"", "0", "-1", "1.0", "bad"}) {
            var invalid = get("/api/problems/002?version=" + version);
            assertThat(invalid.status()).isEqualTo(400);
            assertThat(invalid.body().path("code").stringValue()).isEqualTo("INVALID_REQUEST");
        }
    }

    @Test
    void createsTheRequestedCaseAndStoresItsClientJudgement() throws Exception {
        var published = get("/api/problems/002").body();
        assertThat(published.path("version").intValue()).isEqualTo(2);
        assertThat(published.path("cases")).extracting(item -> item.path("caseId").stringValue())
                .containsExactly("case-1", "case-2");
        assertRulesMatchPack(published, "002", 2);
        var historical = get("/api/problems/002?version=1").body();
        assertThat(historical.path("version").intValue()).isEqualTo(1);
        assertThat(historical.path("publishedVersion").intValue()).isEqualTo(2);
        assertThat(historical.path("cases")).hasSize(1);
        assertRulesMatchPack(historical, "002", 1);

        var intent = new java.util.HashMap<>(createBody("{{requirement}}"));
        intent.put("caseId", "case-2");
        String key = UUID.randomUUID().toString();
        var created = post("/api/runs", intent, key, token);
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.body().path("caseId").stringValue()).isEqualTo("case-2");
        assertThat(created.body().at("/messages/0/content")).isEqualTo(published.at("/cases/1/variables/requirement"));
        var correct = post("/api/runs", intent, UUID.randomUUID().toString(), token);
        assertThat(correct.status()).isEqualTo(201);

        intent.put("caseId", "case-1");
        assertThat(post("/api/runs", intent, key, token).body().path("code").stringValue())
                .isEqualTo("IDEMPOTENCY_CONFLICT");
        var firstCase = post("/api/runs", intent, UUID.randomUUID().toString(), token);
        assertThat(firstCase.status()).isEqualTo(201);
        var pack = catalog.loadPublished("002");
        String firstAnswer = pack.findCase("case-1").fixtures().get(0).path("rawOutput").stringValue();
        String secondAnswer = pack.findCase("case-2").fixtures().get(0).path("rawOutput").stringValue();
        assertThat(complete(id(firstCase), firstAnswer).body().path("verdict").stringValue()).isEqualTo("PASSED");
        var wrongCase = complete(id(created), firstAnswer, judgement("WRONG_ANSWER",
                List.of(check("json", "PASS"), check("schema", "PASS"), check("boundary-mapping", "FAIL")))).body();
        assertThat(wrongCase.path("verdict").stringValue()).isEqualTo("WRONG_ANSWER");
        assertThat(wrongCase.path("caseId").stringValue()).isEqualTo("case-2");
        assertThat(wrongCase.path("checks")).anySatisfy(check -> {
            assertThat(check.path("id").stringValue()).isEqualTo("boundary-mapping");
            assertThat(check.path("status").stringValue()).isEqualTo("FAIL");
        });
        assertThat(complete(id(correct), secondAnswer).body().path("verdict").stringValue()).isEqualTo("PASSED");
        intent.put("caseId", "case-3");
        assertThat(post("/api/runs", intent, UUID.randomUUID().toString(), token).body().path("code").stringValue())
                .isEqualTo("INVALID_CASE");
    }

    @Test
    void usesTheExistingRunContractForDirectMode() throws Exception {
        String key = UUID.randomUUID().toString();
        var direct = new java.util.HashMap<>(createBody("{{requirement}}"));
        direct.put("mode", "DIRECT");
        var created = post("/api/runs", direct, key, token);
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.body().path("mode").stringValue()).isEqualTo("DIRECT");
        assertThat(post("/api/runs", direct, key, token).body()).isEqualTo(created.body());
        assertThat(create(key, "{{requirement}}").body().path("code").stringValue()).isEqualTo("IDEMPOTENCY_CONFLICT");
        direct.put("baseUrl", "https://model.example");
        assertThat(post("/api/runs", direct, UUID.randomUUID().toString(), token).body().path("code").stringValue())
                .isEqualTo("UNKNOWN_FIELD");
        direct.remove("baseUrl");
        direct.put("mode", "PROXY");
        assertThat(post("/api/runs", direct, UUID.randomUUID().toString(), token).body().path("code").stringValue())
                .isEqualTo("INVALID_MODE");
        String raw = catalog.loadPublished("002").findCase("case-1").fixtures().path(0).path("rawOutput").stringValue();
        assertThat(complete(id(created), raw).body().path("verdict").stringValue()).isEqualTo("PASSED");
    }

    @Test
    void cancelsDirectRunWithoutStoringPartialOutputOrJudging() throws Exception {
        var direct = new java.util.HashMap<>(createBody("{{requirement}}"));
        direct.put("mode", "DIRECT");
        var created = post("/api/runs", direct, UUID.randomUUID().toString(), token);
        assertThat(created.status()).isEqualTo(201);
        String runPath = "/api/runs/" + id(created);
        String resultPath = runPath + "/result";

        var partial = post(resultPath, Map.of("status", "CANCELED", "rawOutput", "{"), null, token);
        assertThat(partial.status()).isEqualTo(400);
        assertThat(partial.body().path("code").stringValue()).isEqualTo("UNKNOWN_FIELD");
        assertThat(get(runPath).body().path("status").stringValue()).isEqualTo("PENDING");

        var cancellation = Map.of("status", "CANCELED");
        var canceled = post(resultPath, cancellation, null, token);
        assertThat(canceled.status()).isEqualTo(200);
        assertThat(canceled.body().path("status").stringValue()).isEqualTo("CANCELED");
        assertThat(canceled.body().path("rawOutput").isNull()).isTrue();
        assertThat(canceled.body().path("verdict").isNull()).isTrue();
        assertThat(post(resultPath, cancellation, null, token)).isEqualTo(canceled);
        assertThat(complete(id(created), "{}").status()).isEqualTo(409);
        assertThat(get(runPath).body()).isEqualTo(canceled.body());
    }

    @Test
    void guardsMutationAndRejectsBadFieldsAndOversizeAtBothLevels() throws Exception {
        String key = UUID.randomUUID().toString();
        assertThat(post("/api/runs", createBody("{{requirement}}"), key, null).status()).isEqualTo(403);
        var crossSite = client.send(request("/api/practice/session").header("Sec-Fetch-Site", "cross-site").GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(crossSite.statusCode()).isEqualTo(403);

        var extra = PracticeRuns.JSON.createObjectNode().setAll((tools.jackson.databind.node.ObjectNode)
                PracticeRuns.JSON.valueToTree(createBody("{{requirement}}")));
        extra.put("schema", "{}");
        assertThat(post("/api/runs", extra, key, token).body().path("code").stringValue()).isEqualTo("UNKNOWN_FIELD");
        assertThat(create(key, "removed variable").status()).isEqualTo(422);
        assertThat(create(key, "界".repeat(3000) + "{{requirement}}").status()).isEqualTo(413);
        var duplicate = request("/api/runs").header("Content-Type", "application/json").header("X-Practice-CSRF", token)
                .header("Idempotency-Key", key).POST(HttpRequest.BodyPublishers.ofString("{\"version\":1,\"version\":2}")).build();
        assertThat(client.send(duplicate, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(400);
        String id = id(create(key, "{{requirement}}"));
        assertThat(post("/api/runs/" + id + "/result", Map.of("status", "COMPLETED", "rawOutput", "{}",
                "headers", Map.of()), null, token).status()).isEqualTo(400);
        assertThat(complete(id, "界".repeat(90_000)).status()).isEqualTo(413);
        byte[] bytes = " ".repeat(1_600_000).getBytes();
        var chunked = request("/api/runs/" + id + "/result").header("Content-Type", "application/json")
                .header("X-Practice-CSRF", token).POST(HttpRequest.BodyPublishers.ofInputStream(
                        () -> new ByteArrayInputStream(bytes))).build();
        assertThat(client.send(chunked, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(413);
        assertThat(get("/api/runs/" + id).body().path("status").stringValue()).isEqualTo("PENDING");
    }

    @Test
    void exposesTextOutputModeAndAssertionsWithoutJudge() throws Exception {
        var response = get("/api/problems/004?version=1");
        assertThat(response.status()).isEqualTo(200);
        var detail = response.body();
        assertThat(detail.path("outputMode").stringValue()).isEqualTo("text");
        assertThat(detail.has("judge")).isFalse();
        var source = PracticeRuns.JSON.readTree(Files.readString(
                Path.of("../content/problems/004/v1/cases/case-1.json")));
        assertThat(detail.at("/cases/0/assertions")).isEqualTo(source.path("assertions"));
    }

    @Test
    void storesTextPassAndWrongAnswerWithOriginalOutput() throws Exception {
        var textCase = catalog.loadVersion("004", 1).findCase("case-1");
        for (JsonNode fixture : textCase.fixtures()) {
            var failed = fixture.path("failedCheckIds");
            var checks = new java.util.ArrayList<Map<String, String>>();
            for (JsonNode assertion : textCase.assertions()) {
                String id = assertion.path("id").stringValue();
                boolean failedCheck = failed.valueStream().anyMatch(node -> id.equals(node.stringValue()));
                checks.add(check(id, failedCheck ? "FAIL" : "PASS"));
            }
            String raw = fixture.path("rawOutput").stringValue();
            String verdict = fixture.path("verdict").stringValue();
            String runId = createTextRun();
            var result = complete(runId, raw, judgement(verdict, checks));
            assertThat(result.status()).as("%s", fixture.path("id")).isEqualTo(200);
            assertThat(result.body().path("verdict").stringValue()).isEqualTo(verdict);
            assertThat(result.body().path("rawOutput").stringValue()).isEqualTo(raw);
            assertThat(result.body().path("checks")).isEqualTo(PracticeRuns.JSON.valueToTree(checks));
            assertThat(result.body().path("judgedBy").stringValue()).isEqualTo("client");
            assertThat(jdbc.sql("SELECT raw_output, verdict FROM runs WHERE id = ?").param(runId).query().singleRow())
                    .containsEntry("raw_output", raw).containsEntry("verdict", verdict);
        }
    }

    @Test
    void storesCourseJudgementUsingTheCaseAssertionId() throws Exception {
        var created = post("/api/runs", Map.of("problemId", "005", "version", 1, "caseId", "case-1", "mode", "D0",
                "slots", Map.of("system", "请整理周报。"), "requestParams", Map.of()), UUID.randomUUID().toString(), token);
        assertThat(created.status()).isEqualTo(201);
        String runId = id(created);
        String raw = "待办：确认采购。\n决定：试行新排班。";
        var expected = List.of("决定：", "待办：");
        var actual = List.of("待办：");
        var wrongId = Map.of("id", "linePrefixesInOrder", "path", "", "status", "FAIL",
                "code", "MISSING_WORD", "expected", expected, "actual", actual);
        var rejected = complete(runId, raw, judgement("WRONG_ANSWER", List.of(wrongId)));
        assertThat(rejected.status()).isEqualTo(422);
        assertThat(rejected.body().path("code").stringValue()).isEqualTo("INVALID_RESULT");
        assertThat(get("/api/runs/" + runId).body().path("status").stringValue()).isEqualTo("PENDING");

        var checks = List.of(Map.of("id", "heading-order", "path", "", "status", "FAIL",
                "code", "MISSING_WORD", "expected", expected, "actual", actual));
        var accepted = complete(runId, raw, judgement("WRONG_ANSWER", checks));
        assertThat(accepted.status()).isEqualTo(200);
        assertThat(accepted.body().path("checks")).isEqualTo(PracticeRuns.JSON.valueToTree(checks));
        assertThat(accepted.body().path("verdict").stringValue()).isEqualTo("WRONG_ANSWER");
        assertThat(accepted.body().path("judgedBy").stringValue()).isEqualTo("client");
    }

    @Test
    void rejectsInvalidTextJudgementsWithoutChangingAnyRunColumn() throws Exception {
        String id = createTextRun();
        var pending = jdbc.sql("SELECT * FROM runs WHERE id = ?").param(id).query().singleRow();
        String raw = "示例。";
        var legacy = post("/api/runs/" + id + "/result", Map.of("status", "COMPLETED", "rawOutput", raw), null, token);
        assertThat(legacy.status()).isEqualTo(422);
        assertThat(legacy.body().path("code").stringValue()).isEqualTo("INVALID_RESULT");
        assertThat(jdbc.sql("SELECT * FROM runs WHERE id = ?").param(id).query().singleRow()).isEqualTo(pending);

        var invalidGrades = List.of(
                judgement("FORMAT_ERROR", List.of(check("one-sentence", "FAIL"))),
                judgement("FORMAT_ERROR", List.of(check("json", "FAIL"))),
                judgement("PASSED", List.of(check("json", "PASS"), check("one-sentence", "PASS"))),
                judgement("PASSED", List.of(check("schema", "PASS"), check("max-40-chars", "PASS"))),
                judgement("PASSED", List.of(check("one-sentence", "FAIL"))),
                judgement("PASSED", List.of(check("unknown", "PASS"))),
                judgement("WRONG_ANSWER", List.of(check("max-40-chars", "PASS"))),
                judgement("WRONG_ANSWER", List.of()));
        for (var invalid : invalidGrades) {
            var rejected = complete(id, raw, invalid);
            assertThat(rejected.status()).as("%s", invalid).isEqualTo(422);
            assertThat(rejected.body().path("code").stringValue()).isEqualTo("INVALID_RESULT");
            assertThat(jdbc.sql("SELECT * FROM runs WHERE id = ?").param(id).query().singleRow()).isEqualTo(pending);
        }
    }

    @Test
    void rejectsInvalidClientJudgementsWithoutChangingAnyRunColumn() throws Exception {
        var run = create(UUID.randomUUID().toString(), "{{requirement}}");
        String id = id(run);
        var pending = jdbc.sql("SELECT * FROM runs WHERE id = ?").param(id).query().singleRow();
        String path = "/api/runs/" + id + "/result";
        var legacy = post(path, Map.of("status", "COMPLETED", "rawOutput", "{}"), null, token);
        assertThat(legacy.status()).isEqualTo(422);
        assertThat(legacy.body().path("code").stringValue()).isEqualTo("INVALID_RESULT");
        assertThat(jdbc.sql("SELECT * FROM runs WHERE id = ?").param(id).query().singleRow()).isEqualTo(pending);
        var invalidGrades = List.of(
                judgement("UNKNOWN", List.of(check("json", "PASS"))),
                judgement("PASSED", java.util.Collections.nCopies(65, check("json", "PASS"))),
                judgement("PASSED", List.of(check("unknown", "PASS"))),
                judgement("PASSED", List.of(check("schema", "SKIP"))),
                judgement("PASSED", List.of(check("schema", "FAIL"))),
                judgement("FORMAT_ERROR", List.of(check("boundary-mapping", "FAIL"))),
                judgement("WRONG_ANSWER", List.of(check("json", "PASS"), check("boundary-mapping", "FAIL"))),
                judgement("WRONG_ANSWER", List.of(check("json", "PASS"), check("schema", "PASS"))),
                judgement("WRONG_ANSWER", List.of(check("json", "PASS"), check("schema", "FAIL"),
                        check("boundary-mapping", "FAIL"))),
                judgement("PASSED", List.of(Map.of("id", "json", "status", "PASS", "extra", true))),
                Map.of("verdict", "PASSED", "checks", Map.of()),
                Map.of("verdict", "PASSED", "checks", List.of(), "extra", true));
        for (var invalid : invalidGrades) {
            var rejected = complete(id, "{}", invalid);
            assertThat(rejected.status()).as("%s", invalid).isEqualTo(422);
            assertThat(rejected.body().path("code").stringValue()).isEqualTo("INVALID_RESULT");
            assertThat(jdbc.sql("SELECT * FROM runs WHERE id = ?").param(id).query().singleRow()).isEqualTo(pending);
        }
    }

    @Test
    void storesTheRunsPinnedHashAfterPublicationAdvances() throws Exception {
        var previous = catalog.loadVersion("002", 1);
        var current = catalog.loadPublished("002");
        doReturn(previous).when(catalog).loadPublished("002");
        var intent = new java.util.HashMap<>(createBody("{{requirement}}"));
        intent.put("version", 1);
        var oldRun = post("/api/runs", intent, UUID.randomUUID().toString(), token);
        assertThat(oldRun.status()).isEqualTo(201);
        doReturn(current).when(catalog).loadPublished("002");

        String id = id(oldRun);
        var accepted = complete(id, "{}", passed());
        assertThat(accepted.status()).isEqualTo(200);
        assertThat(accepted.body().path("version").intValue()).isEqualTo(1);
        var hashes = PracticeRuns.JSON.readTree(Files.readString(Path.of("../content/problems/hashes.json")));
        assertThat(jdbc.sql("SELECT rules_hash FROM runs WHERE id = ?").param(id).query(String.class).single())
                .isEqualTo(hashes.at("/002/1").stringValue())
                .isNotEqualTo(hashes.at("/002/2").stringValue());
    }

    @Test
    void storesClientChecksAndOpaqueOutputAndUsesJudgementForIdempotency() throws Exception {
        String id = id(create(UUID.randomUUID().toString(), "{{requirement}}"));
        String prefix = " \r\n原始正文\t";
        String raw = prefix + " ".repeat(256 * 1024 - prefix.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        String checks = """
                [{"id":"json","status":"PASS","path":"","code":"","expected":{},"actual":{"a":1,"b":2}}]
                """;
        var accepted = complete(id, raw, Map.of("verdict", "PASSED", "checks", PracticeRuns.JSON.readTree(checks)));
        assertThat(accepted.status()).isEqualTo(200);
        assertThat(accepted.body().path("checks")).isEqualTo(PracticeRuns.JSON.readTree(checks));
        assertThat(accepted.body().path("rawOutput").stringValue()).isEqualTo(raw);
        String reordered = """
                [{"status":"PASS","actual":{"b":2,"a":1},"expected":{},"code":"","path":"","id":"json"}]
                """;
        assertThat(complete(id, raw, Map.of("verdict", "PASSED", "checks", PracticeRuns.JSON.readTree(reordered))))
                .isEqualTo(accepted);
        assertThat(complete(id, raw, judgement("FORMAT_ERROR", List.of(check("json", "FAIL")))).status())
                .isEqualTo(409);
        assertThat(get("/api/runs/" + id).body()).isEqualTo(accepted.body());
    }

    @Test
    void validatesSlotNamesAgainstThePackAfterCheckingIdempotency() throws Exception {
        String key = UUID.randomUUID().toString();
        var template = "{{requirement}}";
        var intent = new java.util.HashMap<>(createBody(template));
        intent.put("slots", java.util.List.of(template));
        var invalidShape = post("/api/runs", intent, key, token);
        assertThat(invalidShape.status()).isEqualTo(400);
        assertThat(invalidShape.body().path("code").stringValue()).isEqualTo("INVALID_REQUEST");

        for (var slots : java.util.List.of(Map.<String, String>of(), Map.of("system", template),
                Map.of("user", template, "system", template))) {
            intent.put("slots", slots);
            var invalidSlot = post("/api/runs", intent, key, token);
            assertThat(invalidSlot.status()).isEqualTo(422);
            assertThat(invalidSlot.body().path("code").stringValue()).isEqualTo("INVALID_SLOT");
        }

        var original = create(key, template);
        assertThat(original.status()).isEqualTo(201);
        var conflict = post("/api/runs", intent, key, token);
        assertThat(conflict.status()).isEqualTo(409);
        assertThat(conflict.body().path("code").stringValue()).isEqualTo("IDEMPOTENCY_CONFLICT");
        var replay = create(key, template);
        assertThat(replay.status()).isEqualTo(200);
        assertThat(replay.body()).isEqualTo(original.body());
    }

    @Test
    void separatesFailureAndCancelFromJudgingAndFiltersByOwner() throws Exception {
        String id = id(create(UUID.randomUUID().toString(), "{{requirement}}"));
        var failure = Map.of("status", "FAILED", "failureCode", "TIMEOUT");
        var result = post("/api/runs/" + id + "/result", failure, null, token);
        assertThat(result.body().path("status").stringValue()).isEqualTo("FAILED");
        assertThat(result.body().path("verdict").isNull()).isTrue();
        assertThat(post("/api/runs/" + id + "/result", failure, null, token).status()).isEqualTo(200);
        assertThat(complete(id, "{}").status()).isEqualTo(409);
        String canceled = id(create(UUID.randomUUID().toString(), "{{requirement}}"));
        assertThat(post("/api/runs/" + canceled + "/result", Map.of("status", "CANCELED"), null, token)
                .body().path("status").stringValue()).isEqualTo("CANCELED");
        var other = new PracticeRuns(jdbc, transactionManager, catalog, "another-fixture", Clock.systemUTC());
        other.run(null);
        assertThatThrownBy(() -> other.get(id)).isInstanceOf(PracticeError.class).hasMessage("RESOURCE_NOT_FOUND");
        assertThatThrownBy(() -> other.submit(id, new PracticeRuns.Submission("CANCELED", null, null, Map.of(), null)))
                .isInstanceOf(PracticeError.class).hasMessage("RESOURCE_NOT_FOUND");
    }

    @Test
    void concurrentCreatesAndDifferentResultsHaveOneWinner() throws Exception {
        String key = UUID.randomUUID().toString();
        try (var threads = Executors.newFixedThreadPool(2)) {
            var first = threads.submit(() -> create(key, "{{requirement}}"));
            var second = threads.submit(() -> create(key, "{{requirement}}"));
            var a = first.get(5, TimeUnit.SECONDS);
            var b = second.get(5, TimeUnit.SECONDS);
            assertThat(new int[]{a.status(), b.status()}).containsExactlyInAnyOrder(201, 200);
            String id = id(a);
            assertThat(id(b)).isEqualTo(id);
            var x = threads.submit(() -> complete(id, "{}"));
            var y = threads.submit(() -> complete(id, "[]"));
            var c = x.get(5, TimeUnit.SECONDS);
            var d = y.get(5, TimeUnit.SECONDS);
            assertThat(new int[]{c.status(), d.status()}).containsExactlyInAnyOrder(200, 409);
            assertThat(get("/api/runs/" + id).body()).isEqualTo(c.status() == 200 ? c.body() : d.body());
            assertThat(jdbc.sql("""
                    SELECT count(*) FROM prompt_snapshots s JOIN runs r ON s.id = r.snapshot_id WHERE r.idempotency_key = ?
                    """).param(key).query(Integer.class).single()).isEqualTo(1);
        }
    }

    @Test
    void rechecksExpiryAfterWaitingForSqliteWriteReservation() throws Exception {
        var clock = new ManualClock();
        var service = new PracticeRuns(jdbc, transactionManager, catalog, "expiry-fixture", clock);
        service.run(null);
        String key = UUID.randomUUID().toString();
        var intent = new PracticeRuns.Create("002", 2, "case-1", "D0", Map.of("user", "{{requirement}}"));
        var created = service.create(key, intent).run();
        long expires = Instant.parse(created.expiresAt()).toEpochMilli();
        clock.now.set(expires - 100);
        clock.watch = true;
        var submit = new PracticeRuns.Submission("COMPLETED", "{}", null, Map.of(),
                ClientJudgement.read(PracticeRuns.JSON.valueToTree(passed())));
        try (var connection = data.getConnection(); var statement = connection.createStatement();
                var threads = Executors.newSingleThreadExecutor()) {
            statement.execute("BEGIN IMMEDIATE");
            try {
                var outcome = threads.submit(() -> {
                    try {
                        service.submit(created.runId(), submit);
                        return "ACCEPTED";
                    } catch (PracticeError error) {
                        return error.code;
                    }
                });
                assertThat(clock.read.await(2, TimeUnit.SECONDS)).isTrue();
                Thread.sleep(150);
                assertThat(outcome.isDone()).isFalse();
                clock.now.set(expires);
                statement.execute("COMMIT");
                assertThat(outcome.get(2, TimeUnit.SECONDS)).isEqualTo("RUN_EXPIRED");
            } finally {
                // A test failure before COMMIT must release the manual transaction.
                try {
                    statement.execute("ROLLBACK");
                } catch (java.sql.SQLException ignored) {
                    // COMMIT already released it.
                }
            }
        }
        assertThat(service.get(created.runId()).status()).isEqualTo("EXPIRED");
        assertThat(service.create(key, intent).run().runId()).isEqualTo(created.runId());
        assertThatThrownBy(() -> service.submit(created.runId(), submit)).hasMessage("RUN_EXPIRED");
        assertThat(jdbc.sql("SELECT raw_output FROM runs WHERE id = ?").param(created.runId())
                .query((row, index) -> row.getString(1)).list()).containsExactly((String) null);
    }

    private Response complete(String id, String raw) throws Exception {
        return complete(id, raw, passed());
    }

    private Response complete(String id, String raw, Object grade) throws Exception {
        return post("/api/runs/" + id + "/result",
                Map.of("status", "COMPLETED", "rawOutput", raw, "judgement", grade), null, token);
    }

    private static Map<String, Object> passed() {
        return judgement("PASSED", List.of(check("json", "PASS"), check("schema", "PASS")));
    }

    private static Map<String, Object> judgement(String verdict, List<?> checks) {
        return Map.of("verdict", verdict, "checks", checks);
    }

    private static Map<String, String> check(String id, String status) {
        return Map.of("id", id, "status", status);
    }

    private static void assertRulesMatchPack(JsonNode detail, String id, int version) throws Exception {
        assertThat(detail.path("outputMode").stringValue()).isEqualTo("json");
        Path pack = Path.of("../content/problems", id, "v" + version);
        assertThat(detail.at("/judge/schema"))
                .isEqualTo(PracticeRuns.JSON.readTree(Files.readString(pack.resolve("schema.json"))));
        for (var item : detail.path("cases")) {
            String caseId = item.path("caseId").stringValue();
            var source = PracticeRuns.JSON.readTree(Files.readString(pack.resolve("cases/" + caseId + ".json")));
            assertThat(item.path("assertions")).isEqualTo(source.path("assertions"));
            assertThat(item.has("fixtures")).isFalse();
        }
    }

    private Response create(String key, String prompt) throws Exception {
        return post("/api/runs", createBody(prompt), key, token);
    }

    private String createTextRun() throws Exception {
        var response = post("/api/runs", Map.of("problemId", "004", "version", 1, "caseId", "case-1", "mode", "D0",
                "slots", Map.of("system", "你是一个助手。"), "requestParams", Map.of()), UUID.randomUUID().toString(), token);
        assertThat(response.status()).isEqualTo(201);
        return id(response);
    }

    private static Map<String, Object> createBody(String prompt) {
        return Map.of("problemId", "002", "version", 2, "caseId", "case-1", "mode", "D0",
                "slots", Map.of("user", prompt), "requestParams", Map.of());
    }

    private static String id(Response response) {
        assertThat(response.body().path("runId").isString()).as(response.body().toString()).isTrue();
        return response.body().path("runId").stringValue();
    }

    private Response get(String path) throws Exception {
        return send(request(path).GET().build());
    }

    private Response post(String path, Object body, String key, String csrf) throws Exception {
        var http = request(path).header("Content-Type", "application/json");
        if (key != null) http.header("Idempotency-Key", key);
        if (csrf != null) http.header("X-Practice-CSRF", csrf);
        return send(http.POST(HttpRequest.BodyPublishers.ofString(PracticeRuns.JSON.writeValueAsString(body))).build());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
    }

    private Response send(HttpRequest request) throws Exception {
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(), PracticeRuns.JSON.readTree(response.body()),
                response.headers().firstValue("Location").orElse(null));
    }

    private record Response(int status, JsonNode body, String location) {
    }

    private static class ManualClock extends Clock {
        final AtomicLong now = new AtomicLong(1_000_000);
        final CountDownLatch read = new CountDownLatch(1);
        volatile boolean watch;

        @Override
        public long millis() {
            long value = now.get();
            if (watch) read.countDown();
            return value;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis());
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            if (!ZoneOffset.UTC.equals(zone)) throw new IllegalArgumentException("Expected UTC");
            return this;
        }
    }
}
