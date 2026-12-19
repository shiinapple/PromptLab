package cn.shiinapple.promptpractice.problem;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import cn.shiinapple.promptpractice.PromptPracticeApplication;
import cn.shiinapple.promptpractice.auth.Accounts;
import cn.shiinapple.promptpractice.auth.Sessions;
import cn.shiinapple.promptpractice.practice.ApiInput;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(OutputCaptureExtension.class)
class PresentationIntegrationTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String ADMIN = "/api/admin/problems/001/presentation";
    private static final String PROBLEM = "/api/problems/001";
    private static final String DRAFT = PROBLEM + "/draft";
    private static final String RAW_OUTPUT = "{\"name\":\"Eileen\",\"reply\":\"I can help.\"}";
    private static final Map<String, Object> JUDGEMENT = Map.of("verdict", "PASSED", "score", 100, "checks", List.of(
            Map.of("id", "json", "status", "PASS"), Map.of("id", "schema", "status", "PASS")));
    // The server judges the output; JUDGEMENT above is only the legacy row's stored checks.
    private static final Map<String, Object> RESULT = Map.of("status", "COMPLETED", "rawOutput", RAW_OUTPUT, "judgement", JUDGEMENT);

    @TempDir Path directory;

    @Test
    void updatesPresentationAcrossRestartsWithoutChangingJudgingOrSavedWork(CapturedOutput logs) throws Exception {
        String token = UUID.randomUUID().toString();
        String password = UUID.randomUUID().toString();
        String owner;
        JsonNode baseline;
        JsonNode priorRun;
        JsonNode savedDraft;
        String hash;
        var update = Map.of("title", "Updated 001", "description", "Revised description",
                "i18n", Map.of("hint", "Use JSON"), "defaultSlots", Map.of("system", "Revised system prompt"));
        String body = JSON.writeValueAsString(update);

        try (var server = start(token)) {
            owner = server.context.getBean(Accounts.class).create("owner@example.test", password);
            server.context.getBean(Accounts.class).create("learner@example.test", password);
            var session = server.login("owner@example.test", password);
            var jdbc = server.jdbc();
            hash = hash(jdbc);
            baseline = server.get(PROBLEM, session);
            assertFalse(baseline.has("i18n"));

            savedDraft = server.request(201, "PUT", DRAFT, session, null, JSON.writeValueAsString(Map.of(
                    "version", 1, "caseId", "case-1", "revision", 0, "slots", Map.of("system", "Saved learner draft"))));
            priorRun = server.run(session, baseline.path("defaultSlots"));
            assertEquals("PASSED", priorRun.path("verdict").stringValue());
            var storedRuns = jdbc.sql("SELECT * FROM runs").query().listOfRows();
            var storedPrompts = jdbc.sql("SELECT * FROM prompt_snapshots").query().listOfRows();

            server.request(401, "PUT", ADMIN, null, null, body);
            server.request(401, "PUT", ADMIN, session, "wrong", body);
            server.request(401, "PUT", ADMIN, null, token, body);
            server.request(403, "PUT", ADMIN, new Session(session.cookie(), null), token, body);
            String marker = UUID.randomUUID().toString();
            for (String invalid : List.of(
                    JSON.writeValueAsString(Map.of("title", "ignore", "assertions", marker)),
                    JSON.writeValueAsString(Map.of("i18n", Map.of("requestParams", marker))),
                    "{\"defaultSlots\":{\"user\":\"wrong name\"}}",
                    "{\"defaultSlots\":{}}",
                    "{\"defaultSlots\":{\"system\":\"{{unknown}}\"}}",
                    "{\"title\":\"one\",\"title\":\"two\"}",
                    "{\"title\":\"" + "界".repeat(ApiInput.MAX_SLOT_BYTES / 3 + 1) + "\"}",
                    "{\"title\":\"" + "x".repeat(ApiInput.MAX_SLOT_REQUEST_BYTES) + "\"}")) {
                var error = server.request(400, "PUT", ADMIN, session, token, invalid);
                assertFalse(error.toString().contains(marker));
                assertFalse(error.toString().contains(token));
            }
            server.request(400, "PUT", ADMIN + "?locale=fr", session, token, body);
            assertEquals(0, count(jdbc, "problem_presentation"));
            assertEquals(0, count(jdbc, "problem_presentation_audit"));

            var revision = server.request(200, "PUT", ADMIN, session, token, body)
                    .path("presentationVersion").longValue();
            assertTrue(revision > 0);
            var present = server.get(PROBLEM, session);
            for (String field : update.keySet()) assertEquals(JSON.valueToTree(update.get(field)), present.path(field));
            for (String field : List.of("version", "messages", "cases", "slots")) {
                assertEquals(baseline.path(field), present.path(field));
            }
            assertEquals("Updated 001", server.get("/api/problems", session).path("items").path(0).path("title").stringValue());
            assertNotEquals("Updated 001", server.get(PROBLEM + "?locale=en", session).path("title").stringValue());

            assertEquals(storedRuns, jdbc.sql("SELECT * FROM runs").query().listOfRows());
            assertEquals(storedPrompts, jdbc.sql("SELECT * FROM prompt_snapshots").query().listOfRows());
            assertEquals(priorRun, server.get("/api/runs/" + priorRun.path("runId").stringValue(), session));
            assertEquals(savedDraft, server.get(DRAFT, session));
            var learner = server.login("learner@example.test", password);
            assertTrue(server.get(DRAFT, learner).path("draft").isNull());
            var laterRun = server.run(learner, present.path("defaultSlots"));
            assertEquals(priorRun.path("verdict"), laterRun.path("verdict"));
            assertEquals(priorRun.path("checks"), laterRun.path("checks"));
            assertNotEquals(priorRun.path("messages"), laterRun.path("messages"));
            assertEquals(hash, hash(jdbc));

            var apiRow = overlay(jdbc);
            jdbc.sql("DELETE FROM problem_presentation").update();
            assertEquals(baseline, server.get(PROBLEM, session));
            var command = cli(body, "zh-CN");
            assertEquals(0, command.exit(), command.error());
            assertEquals(apiRow, overlay(jdbc));
            assertEquals(present, server.get(PROBLEM, session));
            assertTrue(JSON.readTree(command.output()).path("presentationVersion").longValue() > revision);

            var audit = jdbc.sql("SELECT * FROM problem_presentation_audit ORDER BY presentation_version")
                    .query().listOfRows();
            assertEquals(List.of("api", "cli"), audit.stream().map(row -> row.get("source")).toList());
            assertEquals(owner, audit.getFirst().get("operator"));
            assertEquals("001", audit.getFirst().get("problem_id"));
            assertTrue(((Number) audit.getFirst().get("updated_at")).longValue() > 0);
            assertEquals(List.of("defaultSlots.system", "description", "i18n.hint", "title"),
                    JSON.readTree(audit.getFirst().get("fields_json").toString()).valueStream().map(JsonNode::stringValue).toList());
            assertFalse(audit.toString().contains(token));

            assertEquals(2, cli("{\"title\":\"ignore\",\"schema\":\"" + marker + "\"}", "zh-CN").exit());
            assertEquals(2, cli(body, "fr").exit());
            assertEquals(2, cli("{\"defaultSlots\":{\"user\":\"x\"}}", "zh-CN").exit());
            assertEquals(apiRow, overlay(jdbc));
            assertEquals(2, count(jdbc, "problem_presentation_audit"));

            server.request(200, "PUT", ADMIN, session, token, "{\"description\":\"Second revision\"}");
            assertEquals("Use JSON", server.get(PROBLEM, session).path("i18n").path("hint").stringValue());
            server.request(200, "PUT", ADMIN, session, token, "{\"i18n\":{\"hint\":\"New hint\"}}");
            assertEquals("Second revision", server.get(PROBLEM, session).path("description").stringValue());
            assertEquals("New hint", server.get(PROBLEM, session).path("i18n").path("hint").stringValue());
        }

        try (var server = start(null, "--promptpractice.admin.token=" + UUID.randomUUID())) {
            var session = server.login("owner@example.test", password);
            server.request(404, "PUT", ADMIN, session, token, body);
            assertEquals("Updated 001", server.get(PROBLEM, session).path("title").stringValue());
            assertEquals(hash, hash(server.jdbc()));
            assertEquals(savedDraft, server.get(DRAFT, session));
            assertEquals(priorRun, server.get("/api/runs/" + priorRun.path("runId").stringValue(), session));
        }
        assertFalse(logs.getAll().contains(token));
    }

    @Test
    void migratesV8ThroughV10WithExistingDataAndVerifiesIntegrity() throws Exception {
        String owner;
        String password = UUID.randomUUID().toString();
        Map<String, Object> legacyRun;
        Map<String, Object> legacySnapshot;
        try (var server = start(null, "--spring.flyway.target=8", "--prompt-practice.content.import-on-startup=false")) {
            var jdbc = server.jdbc();
            assertEquals("8", version(jdbc));
            owner = server.context.getBean(Accounts.class).create("existing@example.test", password);
            jdbc.sql("INSERT INTO user_settings VALUES (?, 'en', '{}', 1)").param(owner).update();
            // The lab database registered problem 001 v1 (hash and case only) before problem content moved into it.
            jdbc.sql("INSERT INTO problem_versions(problem_id, version, content_hash, published_at) VALUES ('001', 1, ?, 1)")
                    .param("38e5e0afff07fbd04e8cfc150cbb9ae82906c5b3459a7e7c4910ecfc88501818").update();
            jdbc.sql("INSERT INTO problem_cases(problem_id, version, case_id) VALUES ('001', 1, 'case-1')").update();
            jdbc.sql("""
                    INSERT INTO prompt_snapshots (id, user_id, problem_id, version, case_id,
                        slots_json, messages_json, request_params_json, created_at)
                    VALUES ('legacy-snapshot', ?, '001', 1, 'case-1', '{"system":"Existing prompt"}',
                        '[{"role":"system","content":"Existing prompt"}]', '{}', 1)
                    """).param(owner).update();
            jdbc.sql("""
                    INSERT INTO runs (id, user_id, snapshot_id, mode, idempotency_key, create_digest, status,
                        result_digest, raw_output, verdict, checks_json, created_at, expires_at, finished_at)
                    VALUES ('legacy-run', ?, 'legacy-snapshot', 'D0', 'legacy-key', 'create-digest', 'COMPLETED',
                        'result-digest', ?, 'PASSED', ?, 1, 3, 2)
                    """).params(owner, RAW_OUTPUT, JSON.writeValueAsString(JUDGEMENT.get("checks"))).update();
            legacyRun = jdbc.sql("SELECT * FROM runs WHERE id = 'legacy-run'").query().singleRow();
            legacySnapshot = jdbc.sql("SELECT * FROM prompt_snapshots WHERE id = 'legacy-snapshot'").query().singleRow();
        }
        try (var server = start(null, "--spring.flyway.target=9", "--prompt-practice.content.import-on-startup=false")) {
            var jdbc = server.jdbc();
            assertEquals("9", version(jdbc));
            assertEquals("ok", jdbc.sql("PRAGMA integrity_check").query(String.class).single());
            assertTrue(jdbc.sql("PRAGMA foreign_key_check").query().listOfRows().isEmpty());
            assertEquals("en", jdbc.sql("SELECT locale FROM user_settings WHERE user_id = ?")
                    .param(owner).query(String.class).single());
            assertEquals(0, count(jdbc, "problem_presentation"));
            assertEquals(0, count(jdbc, "problem_presentation_audit"));
            assertEquals(legacyRun, jdbc.sql("SELECT * FROM runs WHERE id = 'legacy-run'").query().singleRow());
            assertEquals(legacySnapshot, jdbc.sql("SELECT * FROM prompt_snapshots WHERE id = 'legacy-snapshot'").query().singleRow());
        }
        try (var server = start(null)) {
            var jdbc = server.jdbc();
            // V9 and V10 are already applied on the lab database and must stay as they are; later migrations follow.
            assertEquals(2, jdbc.sql("SELECT count(*) FROM flyway_schema_history WHERE version IN ('9', '10') AND success")
                    .query(Integer.class).single());
            assertEquals("ok", jdbc.sql("PRAGMA integrity_check").query(String.class).single());
            assertTrue(jdbc.sql("PRAGMA foreign_key_check").query().listOfRows().isEmpty());
            var migrated = new java.util.LinkedHashMap<>(
                    jdbc.sql("SELECT * FROM runs WHERE id = 'legacy-run'").query().singleRow());
            assertEquals("server", migrated.remove("judged_by"));
            assertTrue(migrated.containsKey("rules_hash"));
            assertNull(migrated.remove("rules_hash"));
            // V12 adds the case score and reference comparison; legacy rows have neither.
            assertTrue(migrated.containsKey("score") && migrated.containsKey("references_json"));
            assertNull(migrated.remove("score"));
            assertNull(migrated.remove("references_json"));
            assertEquals(legacyRun, migrated);
            assertEquals(legacySnapshot, jdbc.sql("SELECT * FROM prompt_snapshots WHERE id = 'legacy-snapshot'").query().singleRow());
            var session = server.login("existing@example.test", password);
            var run = server.get("/api/runs/legacy-run", session);
            assertEquals("server", run.path("judgedBy").stringValue());
            assertEquals(RAW_OUTPUT, run.path("rawOutput").stringValue());
            assertEquals("PASSED", run.path("verdict").stringValue());
            assertEquals(JSON.valueToTree(JUDGEMENT.get("checks")), run.path("checks"));
            assertEquals("Existing prompt", run.at("/messages/0/content").stringValue());
        }
    }

    private CommandResult cli(String json, String locale) throws Exception {
        Path input = Files.writeString(directory.resolve("update.json"), json);
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        int exit = PresentationCommand.execute(
                new String[]{database().toString(), "001", "1", locale, input.toString()},
                new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
        return new CommandResult(exit, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private Path database() {
        return directory.resolve("presentation test.sqlite3");
    }

    private Server start(String token, String... options) {
        var args = new java.util.ArrayList<>(List.of("--server.port=0",
                "--prompt-practice.database.path=" + database(), "--spring.main.banner-mode=off"));
        args.addAll(List.of(options));
        var environment = new StandardEnvironment();
        Map<String, Object> variables = token == null ? Map.of() : Map.of("PROMPTPRACTICE_ADMIN_TOKEN", token);
        environment.getPropertySources().replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, variables));
        return new Server(new SpringApplicationBuilder(PromptPracticeApplication.class).environment(environment)
                .run(args.toArray(String[]::new)));
    }

    private static String hash(JdbcClient jdbc) {
        return jdbc.sql("SELECT content_hash FROM problem_versions WHERE problem_id = '001' AND version = 1")
                .query(String.class).single();
    }

    private static String version(JdbcClient jdbc) {
        return jdbc.sql("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1")
                .query(String.class).single();
    }

    private static Map<String, Object> overlay(JdbcClient jdbc) {
        return jdbc.sql("SELECT title, description, i18n_json, default_slots_json FROM problem_presentation")
                .query().singleRow();
    }

    private static int count(JdbcClient jdbc, String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Integer.class).single();
    }

    private record CommandResult(int exit, String output, String error) {}
    private record Session(String cookie, String csrf) {}

    private static final class Server implements AutoCloseable {
        private final ConfigurableApplicationContext context;
        private final int port;
        private final HttpClient client = HttpClient.newHttpClient();

        Server(ConfigurableApplicationContext context) {
            this.context = context;
            this.port = context.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
        }

        JdbcClient jdbc() {
            return context.getBean(JdbcClient.class);
        }

        Session login(String email, String password) throws Exception {
            var start = send("GET", "/api/auth/csrf", null, null, null);
            var anonymous = new Session(cookie(start), JSON.readTree(start.body()).path("token").stringValue());
            var login = send("POST", "/api/auth/login", anonymous, null,
                    JSON.writeValueAsString(Map.of("email", email, "password", password)));
            assertEquals(204, login.statusCode());
            String cookie = cookie(login);
            return new Session(cookie, get("/api/auth/csrf", new Session(cookie, null)).path("token").stringValue());
        }

        JsonNode get(String path, Session session) throws Exception {
            return request(200, "GET", path, session, null, null);
        }

        JsonNode run(Session session, JsonNode slots) throws Exception {
            var created = request(201, "POST", "/api/runs", session, null, JSON.writeValueAsString(Map.of(
                    "problemId", "001", "version", 1, "caseId", "case-1", "mode", "D0", "slots", slots)));
            return request(200, "POST", "/api/runs/" + created.path("runId").stringValue() + "/result",
                    session, null, JSON.writeValueAsString(RESULT));
        }

        JsonNode request(int status, String method, String path, Session session, String token, String body) throws Exception {
            var response = send(method, path, session, token, body);
            assertEquals(status, response.statusCode(), method + " " + path + " " + response.body());
            return JSON.readTree(response.body());
        }

        private HttpResponse<String> send(String method, String path, Session session, String token, String body)
                throws Exception {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                    .timeout(java.time.Duration.ofSeconds(15));
            if (session != null) {
                request.header("Cookie", session.cookie());
                if (session.csrf() != null) request.header(Sessions.HEADER, session.csrf());
            }
            if (token != null) request.header("Authorization", "Bearer " + token);
            if (path.equals("/api/runs")) request.header("Idempotency-Key", UUID.randomUUID().toString());
            if (body != null) request.header("Content-Type", "application/json");
            return client.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        }

        private static String cookie(HttpResponse<?> response) {
            return response.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
        }

        @Override
        public void close() {
            client.close();
            context.close();
        }
    }
}
