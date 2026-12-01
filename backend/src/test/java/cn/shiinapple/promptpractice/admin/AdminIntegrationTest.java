package cn.shiinapple.promptpractice.admin;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

/** Admin drafts end to end: access control, revisions, check, publish, export. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class AdminIntegrationTest {
    private static final String ADMIN = "admin-" + UUID.randomUUID() + "@example.test";
    private static final String PASSWORD = UUID.randomUUID().toString();
    @TempDir static Path directory;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("prompt-practice.database.path", () -> directory.resolve("admin.sqlite3").toString());
        registry.add("prompt-practice.admin.emails", () -> " other@example.test, " + ADMIN.toUpperCase() + " ");
    }

    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;

    @Test
    void onlyListedAccountsReachTheAdminApi() throws Exception {
        var learner = register(UUID.randomUUID() + "@example.test");
        assertEquals(403, send("GET", "/api/admin/problems", learner, null).status);
        assertEquals(403, send("PUT", "/api/admin/problems/001/draft", learner,
                Map.of("files", Map.of("problem.json", "{}"), "revision", 0)).status);
        assertEquals(401, send("GET", "/api/admin/problems", new Session(null, null), null).status);
        var admin = register(ADMIN);
        var list = send("GET", "/api/admin/problems", admin, null);
        assertEquals(200, list.status);
        assertEquals("001", list.body.path("items").get(0).path("problemId").stringValue());
        assertEquals(404, send("GET", "/api/admin/problems/1/draft", admin, null).status);
    }

    @Test
    void publishesANewProblemFromTheTemplateWithoutACodeChange() throws Exception {
        var admin = register(ADMIN);
        var start = send("GET", "/api/admin/problems/909/draft", admin, null);
        assertEquals(0, start.body.path("revision").intValue());
        assertEquals(1, start.body.path("version").intValue());
        var files = json.convertValue(start.body.path("files"), new TypeReference<TreeMap<String, String>>() { });

        var check = send("POST", "/api/admin/problems/909/draft/check", admin, Map.of("files", files));
        assertTrue(check.body.path("ok").booleanValue(), check.body.toString());
        assertEquals(2, check.body.path("fixtures").size());

        var broken = new TreeMap<>(files);
        broken.put("problem.json", "{");
        var lint = send("POST", "/api/admin/problems/909/draft/check", admin, Map.of("files", broken));
        assertFalse(lint.body.path("ok").booleanValue());
        assertTrue(lint.body.path("error").stringValue().contains("problem.json"), lint.body.toString());
        var extra = new TreeMap<>(files);
        extra.put("cases/case-9.json", "{}");
        assertTrue(send("POST", "/api/admin/problems/909/draft/check", admin, Map.of("files", extra))
                .body.path("error").stringValue().contains("cases/case-9.json"));

        var saved = send("PUT", "/api/admin/problems/909/draft", admin, Map.of("files", files, "revision", 0));
        assertEquals(1, saved.body.path("revision").intValue());
        assertEquals(409, send("PUT", "/api/admin/problems/909/draft", admin, Map.of("files", files, "revision", 0)).status);
        assertEquals(409, send("POST", "/api/admin/problems/909/draft/publish", admin, Map.of("revision", 2)).status);

        var published = send("POST", "/api/admin/problems/909/draft/publish", admin, Map.of("revision", 1));
        assertEquals(200, published.status, published.body.toString());
        assertEquals(1, published.body.path("version").intValue());
        var learner = register(UUID.randomUUID() + "@example.test");
        var problems = send("GET", "/api/problems", learner, null).body.path("items");
        assertTrue(problems.valueStream().anyMatch(item -> "909".equals(item.path("problemId").stringValue())));
        assertEquals("新题目", send("GET", "/api/problems/909", learner, null).body.path("title").stringValue());

        var export = send("GET", "/api/admin/problems/909/versions/1", admin, null);
        assertEquals(json.valueToTree(files), export.body.path("files"));
        assertEquals(jdbc.sql("SELECT content_hash FROM problem_versions WHERE problem_id = '909'").query(String.class).single(),
                export.body.path("contentHash").stringValue());
        var next = send("GET", "/api/admin/problems/909/draft", admin, null);
        assertEquals(0, next.body.path("revision").intValue());
        assertEquals(2, next.body.path("version").intValue());
        assertTrue(next.body.path("files").path("problem.json").stringValue().contains("\"version\": 2"), next.body.toString());

    }

    @Test
    void revisesABundledProblemAndRefusesFixturesThatDisagreeWithTheJudge() throws Exception {
        var admin = register(ADMIN);
        var start = send("GET", "/api/admin/problems/004/draft", admin, null);
        int version = start.body.path("version").intValue();
        assertTrue(version >= 2);
        var files = json.convertValue(start.body.path("files"), new TypeReference<TreeMap<String, String>>() { });
        assertTrue(send("POST", "/api/admin/problems/004/draft/check", admin, Map.of("files", files)).body.path("ok").booleanValue());

        files.put("fixtures/case-1.json", files.get("fixtures/case-1.json").replaceFirst("\"PASSED\"", "\"WRONG_ANSWER\""));
        var saved = send("PUT", "/api/admin/problems/004/draft", admin, Map.of("files", files, "revision", 0));
        var refused = send("POST", "/api/admin/problems/004/draft/publish", admin,
                Map.of("revision", saved.body.path("revision").intValue()));
        assertEquals(422, refused.status);
        assertEquals("INVALID_PROBLEM", refused.body.path("code").stringValue());
        assertEquals(204, send("DELETE", "/api/admin/problems/004/draft", admin, null).status);
        assertEquals(0, send("GET", "/api/admin/problems/004/draft", admin, null).body.path("revision").intValue());
    }

    private Session register(String email) throws Exception {
        var anonymous = send("GET", "/api/auth/csrf", new Session(null, null), null);
        var session = new Session(anonymous.cookie(), anonymous.body.path("token").stringValue());
        var reply = send("POST", "/api/auth/register", session, Map.of("email", email, "password", PASSWORD));
        if (reply.status == 409) reply = send("POST", "/api/auth/login", session,
                Map.of("email", email, "password", PASSWORD));
        assertTrue(reply.status == 201 || reply.status == 204, reply.body.toString());
        String cookie = reply.setCookie.isEmpty() ? session.cookie : reply.cookie();
        return new Session(cookie, send("GET", "/api/auth/csrf", new Session(cookie, null), null).body.path("token").stringValue());
    }

    private Reply send(String method, String path, Session session, Object body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(10));
        if (session.cookie != null) request.header("Cookie", session.cookie);
        if (session.token != null) request.header("X-Practice-CSRF", session.token);
        if (body != null) request.header("Content-Type", "application/json");
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Reply(response.statusCode(), response.body().isEmpty() ? json.nullNode() : json.readTree(response.body()),
                    response.headers().firstValue("Set-Cookie").orElse(""));
        }
    }

    private record Session(String cookie, String token) {
    }

    private record Reply(int status, JsonNode body, String setCookie) {
        String cookie() {
            return setCookie.split(";", 2)[0];
        }
    }
}
