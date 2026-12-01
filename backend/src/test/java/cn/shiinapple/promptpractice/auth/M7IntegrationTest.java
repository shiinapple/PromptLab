package cn.shiinapple.promptpractice.auth;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "debug=true",
        "logging.level.root=DEBUG",
        "spring.web.resources.add-mappings=false",
        "server.forward-headers-strategy=native",
        "server.tomcat.remoteip.remote-ip-header=X-Forwarded-For",
        "server.tomcat.remoteip.internal-proxies=127.0.0.1/32"
})
@DirtiesContext
@Import(M7IntegrationTest.FailureEndpoint.class)
@ExtendWith(OutputCaptureExtension.class)
class M7IntegrationTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir
    static Path databaseDirectory;

    @DynamicPropertySource
    static void configureDatabase(DynamicPropertyRegistry registry) {
        registry.add("prompt-practice.database.path", () -> databaseDirectory.resolve("m7.sqlite3").toString());
    }

    @LocalServerPort
    int port;

    @Test
    void registrationQuotaIsPerAddressFromTheTrustedProxy() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            for (int attempt = 0; attempt < 5; attempt++) {
                assertEquals(201, auth(client, csrf(client), "register", "192.0.2.10", "register-" + attempt).statusCode());
            }
            assertRateLimited(auth(client, csrf(client), "register", "192.0.2.10", "register-limited"));
            assertEquals(201, auth(client, csrf(client), "register", "192.0.2.11", "register-other").statusCode());
        }
    }

    @Test
    void loginQuotaIsPerAddressFromTheTrustedProxy() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var session = csrf(client);
            for (int attempt = 0; attempt < 60; attempt++) {
                assertEquals(401, auth(client, session, "login", "192.0.2.20", "login-" + attempt).statusCode());
            }
            assertRateLimited(auth(client, session, "login", "192.0.2.20", "login-limited"));
            assertEquals(401, auth(client, session, "login", "192.0.2.21", "login-other").statusCode());
        }
    }

    @Test
    void errorLogsOmitRequestDataAndKeepTheRequestId(CapturedOutput output) throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var session = csrf(client);
            String authorization = "Bearer synthetic-auth-marker";
            String password = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String rawOutput = "synthetic-model-marker";
            String prompt = "synthetic-prompt-marker";
            String email = "synthetic-log@example.test";
            String body = JSON.writeValueAsString(Map.of("password", password, "apiKey", apiKey, "rawOutput", rawOutput,
                    "prompt", prompt, "email", email));
            var failed = client.send(request("/m7-test/failure")
                    .header("Cookie", session.cookie()).header(Sessions.HEADER, session.token())
                    .header("Authorization", authorization)
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(500, failed.statusCode());
            var detail = JSON.readTree(failed.body());
            assertEquals("INTERNAL_ERROR", detail.path("code").asText());
            String requestId = detail.path("requestId").asText();
            assertFalse(requestId.isBlank());
            assertTrue(output.getAll().contains("Unhandled HTTP error, requestId=" + requestId));

            var unsupported = client.send(request("/api/auth/login")
                    .header("Content-Type", "application/x-synthetic-media-marker")
                    .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(415, unsupported.statusCode());
            assertEquals("UNSUPPORTED_MEDIA_TYPE", JSON.readTree(unsupported.body()).path("code").asText());
            String missingPathMarker = "synthetic-missing-path-marker";
            var missing = client.send(request("/" + missingPathMarker).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(404, missing.statusCode());
            var sensitive = Map.ofEntries(
                    Map.entry("cookie", session.cookie().split("=", 2)[1]), Map.entry("CSRF", session.token()),
                    Map.entry("authorization", authorization), Map.entry("password", password),
                    Map.entry("API key", apiKey), Map.entry("model output", rawOutput),
                    Map.entry("prompt", prompt), Map.entry("email", email), Map.entry("request path", missingPathMarker),
                    Map.entry("content type", "synthetic-media-marker"));
            for (var entry : sensitive.entrySet()) {
                assertFalse(output.getAll().contains(entry.getValue()), "Diagnostic output contains " + entry.getKey());
                assertFalse(failed.body().contains(entry.getValue()), "Error response contains " + entry.getKey());
            }
        }
    }

    private static void assertRateLimited(HttpResponse<String> response) {
        assertEquals(429, response.statusCode());
        assertEquals("RATE_LIMITED", JSON.readTree(response.body()).path("code").asText());
        assertEquals("60", response.headers().firstValue("Retry-After").orElseThrow());
    }

    private HttpResponse<String> auth(HttpClient client, Session session, String action, String source, String user)
            throws Exception {
        return client.send(request("/api/auth/" + action)
                .header("Cookie", session.cookie()).header(Sessions.HEADER, session.token())
                .header("X-Forwarded-For", source).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        JSON.writeValueAsString(Map.of("email", user + "@example.test",
                                "password", "test fixture password")))).build(), HttpResponse.BodyHandlers.ofString());
    }

    private Session csrf(HttpClient client) throws Exception {
        var reply = client.send(request("/api/auth/csrf").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, reply.statusCode());
        String cookie = reply.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
        return new Session(cookie, JSON.readTree(reply.body()).path("token").asText());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(6));
    }

    @RestController
    static class FailureEndpoint {
        private final TransactionTemplate transactions;

        FailureEndpoint(PlatformTransactionManager manager) {
            transactions = new TransactionTemplate(manager);
        }

        @PostMapping("/m7-test/failure")
        void fail(HttpServletRequest request) throws Exception {
            var failure = new IllegalStateException(request.getHeader("Cookie") + " "
                    + request.getHeader(Sessions.HEADER) + " " + request.getHeader("Authorization") + " "
                    + request.getReader().readLine());
            transactions.executeWithoutResult(status -> { throw failure; });
        }
    }

    private record Session(String cookie, String token) {}
}
