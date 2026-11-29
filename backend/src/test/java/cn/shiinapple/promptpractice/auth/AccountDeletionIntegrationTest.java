package cn.shiinapple.promptpractice.auth;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class AccountDeletionIntegrationTest {
    private static final String PATH = "/api/account/deletion";
    private static final List<String> OWNED = List.of("user_settings", "drafts",
            "prompt_snapshots", "runs", "submissions");

    @TempDir static Path directory;
    @LocalServerPort int port;
    @Autowired JdbcClient jdbc;
    @Autowired Accounts accounts;
    @Autowired ObjectMapper json;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("prompt-practice.database.path", () -> directory.resolve("deletion.sqlite3").toString());
    }

    @Test
    void deletionRequiresAnActiveSessionAndItsCsrfToken() throws Exception {
        var owner = login(createUser(accounts));
        var other = login(createUser(accounts));
        try (var http = HttpClient.newHttpClient()) {
            populate(http, owner);
            assertEquals(401, send(http, "POST", PATH, null, owner.csrf, null).status);
            var missing = send(http, "POST", PATH, owner.cookie, null, null);
            assertEquals(403, missing.status);
            assertEquals("CSRF_INVALID", missing.body.path("code").asText());
            assertEquals(403, send(http, "POST", PATH, owner.cookie, other.csrf, null).status);
            assertOwnedRows(owner.user.id, 1);
            assertEquals(200, send(http, "GET", "/api/me", owner, null).status);
        }
    }

    @Test
    void exposesNoReadOrWithdrawalRoute() throws Exception {
        var owner = login(createUser(accounts));
        try (var http = HttpClient.newHttpClient()) {
            assertEquals(405, send(http, "GET", PATH, owner, null).status);
            assertEquals(405, send(http, "DELETE", PATH, owner, null).status);
            assertEquals(200, send(http, "GET", "/api/me", owner, null).status);
        }
    }

    @Test
    void deletesOnlyTheCurrentAccountAndImmediatelyRevokesItsSessions() throws Exception {
        var user = createUser(accounts);
        var owner = login(user);
        var secondSession = login(user);
        var other = login(createUser(accounts));
        try (var http = HttpClient.newHttpClient()) {
            String run = populate(http, owner);
            String otherRun = populate(http, other);
            String runPath = "/api/runs/" + run;
            assertOwnedRows(user.id, 1);
            assertEquals(200, send(http, "GET", runPath, owner, null).status);
            var foreignRun = send(http, "GET", runPath, other, null);
            assertEquals(404, foreignRun.status);
            assertEquals("RESOURCE_NOT_FOUND", foreignRun.body.path("code").asText());
            var foreignArchive = send(http, "POST", "/api/submissions", other, Map.of("runId", run));
            assertEquals(404, foreignArchive.status);
            assertEquals("RESOURCE_NOT_FOUND", foreignArchive.body.path("code").asText());

            assertEquals(204, send(http, "POST", PATH, owner, Map.of()).status);
            assertAccountDeleted(user.id);
            assertOwnedRows(user.id, 0);
            for (var deletedSession : List.of(owner, secondSession)) {
                var anonymousCsrf = send(http, "GET", "/api/auth/csrf", deletedSession, null);
                assertEquals(200, anonymousCsrf.status);
                assertNotNull(anonymousCsrf.cookie);
                assertNotEquals(deletedSession.cookie, anonymousCsrf.cookie);
                assertNotEquals(deletedSession.csrf, anonymousCsrf.body.path("token").asText());
            }
            assertEquals(401, send(http, "GET", "/api/me", owner, null).status);
            assertEquals(401, send(http, "GET", runPath, secondSession, null).status);
            var anonymous = csrf(http, null);
            assertEquals(401, send(http, "POST", "/api/auth/login", anonymous.cookie, anonymous.csrf,
                    user.credentials()).status);
            assertEquals(404, send(http, "GET", runPath, other, null).status);
            assertEquals(200, send(http, "GET", "/api/runs/" + otherRun, other, null).status);
            assertOwnedRows(other.user.id, 1);
        }
    }

    @Test
    void concurrentDeletionSubmissionsSucceedOnlyOnce() throws Exception {
        var owner = login(createUser(accounts));
        try (var http = HttpClient.newHttpClient(); var threads = Executors.newFixedThreadPool(2)) {
            populate(http, owner);
            var barrier = new CyclicBarrier(2);
            var first = threads.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return send(http, "POST", PATH, owner, null);
            });
            barrier.await(5, TimeUnit.SECONDS);
            var second = send(http, "POST", PATH, owner, null);
            var firstReply = first.get(5, TimeUnit.SECONDS);
            assertEquals(Set.of(204, 401), Set.of(firstReply.status, second.status));
            var rejected = firstReply.status == 401 ? firstReply : second;
            assertEquals("AUTH_REQUIRED", rejected.body.path("code").asText());
            assertAccountDeleted(owner.user.id);
            assertOwnedRows(owner.user.id, 0);
        }
    }

    @Test
    void failedCascadeKeepsTheAccountDataAndSessionUntilRetry() throws Exception {
        var owner = login(createUser(accounts));
        try (var http = HttpClient.newHttpClient()) {
            populate(http, owner);
            jdbc.sql("""
                    CREATE TRIGGER fail_after_cascade AFTER DELETE ON users
                    BEGIN SELECT RAISE(FAIL, 'simulated deletion failure'); END
                    """).update();
            try {
                assertEquals(500, send(http, "POST", PATH, owner, Map.of()).status);
                assertTrue(accounts.active(owner.user.id).isPresent());
                assertOwnedRows(owner.user.id, 1);
                assertEquals(200, send(http, "GET", "/api/me", owner, null).status);
            } finally {
                jdbc.sql("DROP TRIGGER fail_after_cascade").update();
            }
            assertEquals(204, send(http, "POST", PATH, owner, Map.of()).status);
            assertOwnedRows(owner.user.id, 0);
            assertEquals(401, send(http, "GET", "/api/me", owner, null).status);
        }
    }

    private void assertAccountDeleted(String userId) {
        assertEquals(0, jdbc.sql("SELECT count(*) FROM users WHERE id = ?")
                .param(userId).query(Integer.class).single());
    }

    private void assertOwnedRows(String userId, int count) {
        for (String table : OWNED) assertEquals(count, count(table, userId), table);
    }

    private int count(String table, String userId) {
        return jdbc.sql("SELECT count(*) FROM " + table + " WHERE user_id = ?").param(userId).query(Integer.class).single();
    }

    private String populate(HttpClient http, Session session) throws Exception {
        assertEquals(200, send(http, "PATCH", "/api/settings", session, Map.of("locale", "en")).status);
        var slots = Map.of("user", "{{requirement}}");
        assertEquals(201, send(http, "PUT", "/api/problems/002/draft", session,
                Map.of("version", 2, "revision", 0, "caseId", "case-1", "slots", slots)).status);
        var created = send(http, "POST", "/api/runs", session, Map.of("problemId", "002", "version", 2,
                "caseId", "case-1", "mode", "D0", "slots", slots));
        assertEquals(201, created.status);
        String run = created.body.path("runId").asText();
        assertEquals(200, send(http, "POST", "/api/runs/" + run + "/result", session,
                Map.of("status", "COMPLETED", "rawOutput", "{}", "judgement",
                        Map.of("verdict", "FORMAT_ERROR", "checks",
                                java.util.List.of(Map.of("id", "schema", "status", "FAIL"))))).status);
        assertEquals(201, send(http, "POST", "/api/submissions", session, Map.of("runId", run)).status);
        return run;
    }

    private static User createUser(Accounts accounts) {
        String email = UUID.randomUUID() + "@example.test";
        String password = UUID.randomUUID().toString();
        return new User(accounts.create(email, password), email, password);
    }

    private Session login(User user) throws Exception {
        try (var http = HttpClient.newHttpClient()) {
            var before = csrf(http, null);
            var login = send(http, "POST", "/api/auth/login", before.cookie, before.csrf, user.credentials());
            assertEquals(204, login.status);
            var authenticated = csrf(http, login.cookie);
            return new Session(user, login.cookie, authenticated.csrf);
        }
    }

    private Session csrf(HttpClient http, String cookie) throws Exception {
        var response = send(http, "GET", "/api/auth/csrf", cookie, null, null);
        assertEquals(200, response.status);
        return new Session(null, cookie == null ? response.cookie : cookie, response.body.path("token").asText());
    }

    private Reply send(HttpClient http, String method, String path, Session session, Object data) throws Exception {
        return send(http, method, path, session.cookie, session.csrf, data);
    }

    private Reply send(HttpClient http, String method, String path, String cookie, String csrf, Object data) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(5));
        if (cookie != null) request.header("Cookie", cookie);
        if (csrf != null) request.header(Sessions.HEADER, csrf);
        if (data != null) request.header("Content-Type", "application/json");
        if (path.equals("/api/runs") && method.equals("POST")) request.header("Idempotency-Key", UUID.randomUUID().toString());
        var response = http.send(request.method(method, data == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(data))).build(), HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), json.readTree(response.body()),
                response.headers().firstValue("Set-Cookie").map(header -> header.split(";", 2)[0]).orElse(null));
    }

    private record User(String id, String email, String password) {
        Map<String, String> credentials() { return Map.of("email", email, "password", password); }
    }

    private record Session(User user, String cookie, String csrf) {}
    private record Reply(int status, JsonNode body, String cookie) {}
}
