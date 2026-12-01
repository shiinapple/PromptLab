package cn.shiinapple.promptpractice.auth;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Instant;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class EmailFlowsIntegrationTest {
    private static final Pattern LINK = Pattern.compile("https://lab\\.example/#(verify|reset)=([A-Za-z0-9_-]{43})");

    @Nested
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
    @DirtiesContext
    class Enabled extends Client {
        @TempDir static Path directory;
        @MockitoBean Mailer mailer;
        @Autowired JdbcClient jdbc;

        @DynamicPropertySource
        static void properties(DynamicPropertyRegistry registry) {
            registry.add("prompt-practice.database.path", () -> directory.resolve("mail.sqlite3").toString());
            registry.add("prompt-practice.mail.enabled", () -> "true");
            registry.add("prompt-practice.public-url", () -> "https://lab.example/");
        }

        @Test
        void verifiesEmailAndResetsPasswordWithSingleUseLinks() throws Exception {
            try (var http = HttpClient.newHttpClient()) {
                assertTrue(send(http, "GET", "/api/auth/options", null, null).body.path("mail").asBoolean());
                String email = "Mail-" + UUID.randomUUID() + "@Example.test";
                String normalized = Accounts.normalizeEmail(email);
                var anonymous = csrf(http, null);
                var registered = send(http, "POST", "/api/auth/register", anonymous,
                        Map.of("email", email, "password", "first-password-123"));
                assertEquals(201, registered.status);
                var session = csrf(http, registered.cookie);
                String verify = mailed(normalized, "verify");
                assertNull(jdbc.sql("SELECT token_hash FROM email_tokens WHERE token_hash = ?").param(verify)
                        .query(String.class).optional().orElse(null), "only the digest is stored");
                assertFalse(send(http, "GET", "/api/me", session, null).body.path("emailVerified").asBoolean());

                // 1: within the cooldown a resend sends nothing new.
                assertEquals(202, send(http, "POST", "/api/auth/email/resend", session, null).status);
                verifyNoMoreInteractions(mailer);
                // 2, 3: links work once, and from a session that is not signed in.
                var stranger = csrf(http, null);
                assertEquals(204, send(http, "POST", "/api/auth/email/verify", stranger, Map.of("token", verify)).status);
                assertTrue(send(http, "GET", "/api/me", session, null).body.path("emailVerified").asBoolean());
                assertError(send(http, "POST", "/api/auth/email/verify", stranger, Map.of("token", verify)), 400, "TOKEN_INVALID");

                // 4: unknown addresses get the same answer and no mail.
                assertEquals(202, send(http, "POST", "/api/auth/password/forgot", stranger,
                        Map.of("email", "nobody-" + UUID.randomUUID() + "@example.test")).status);
                verifyNoMoreInteractions(mailer);
                // 5, 6: one reset mail per cooldown.
                assertEquals(202, send(http, "POST", "/api/auth/password/forgot", stranger, Map.of("email", email)).status);
                String reset = mailed(normalized, "reset");
                assertEquals(202, send(http, "POST", "/api/auth/password/forgot", stranger, Map.of("email", email)).status);
                verifyNoMoreInteractions(mailer);

                // 7: a weak password does not consume the link.
                assertError(send(http, "POST", "/api/auth/password/reset", stranger,
                        Map.of("token", reset, "password", "short")), 400, "INVALID_PASSWORD");
                // 8: reset signs out existing sessions.
                assertEquals(204, send(http, "POST", "/api/auth/password/reset", stranger,
                        Map.of("token", reset, "password", "second-password-456")).status);
                assertEquals(401, send(http, "GET", "/api/me", session, null).status);
                var fresh = csrf(http, null);
                assertError(send(http, "POST", "/api/auth/login", fresh,
                        Map.of("email", email, "password", "first-password-123")), 401, "INVALID_CREDENTIALS");
                assertEquals(204, send(http, "POST", "/api/auth/login", fresh,
                        Map.of("email", email, "password", "second-password-456")).status);
                // 9: used links stay used.
                assertError(send(http, "POST", "/api/auth/password/reset", stranger,
                        Map.of("token", reset, "password", "third-password-789")), 400, "TOKEN_INVALID");

                // 10: expired links are rejected.
                String userId = jdbc.sql("SELECT id FROM users WHERE email_normalized = ?").param(normalized)
                        .query(String.class).single();
                long past = Instant.now().minusSeconds(3600).toEpochMilli();
                jdbc.sql("INSERT INTO email_tokens VALUES (?, ?, 'RESET_PASSWORD', ?, ?)")
                        .params(EmailFlows.digest("expired-token"), userId, past, past + 1).update();
                assertError(send(http, "POST", "/api/auth/password/reset", stranger,
                        Map.of("token", "expired-token", "password", "third-password-789")), 400, "TOKEN_INVALID");
                // 11: link endpoints are rate limited per source address.
                assertError(send(http, "POST", "/api/auth/password/forgot", stranger, Map.of("email", email)), 429, "RATE_LIMITED");
            }
        }

        private String mailed(String to, String kind) {
            var body = ArgumentCaptor.forClass(String.class);
            verify(mailer).send(eq(to), anyString(), body.capture());
            clearInvocations(mailer);
            var link = LINK.matcher(body.getValue());
            assertTrue(link.find(), body.getValue());
            assertEquals(kind, link.group(1));
            return link.group(2);
        }
    }

    @Nested
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
    @DirtiesContext
    class Disabled extends Client {
        @TempDir static Path directory;

        @DynamicPropertySource
        static void properties(DynamicPropertyRegistry registry) {
            registry.add("prompt-practice.database.path", () -> directory.resolve("nomail.sqlite3").toString());
        }

        @Test
        void registrationWorksAndMailEndpointsAreOff() throws Exception {
            try (var http = HttpClient.newHttpClient()) {
                assertFalse(send(http, "GET", "/api/auth/options", null, null).body.path("mail").asBoolean());
                var anonymous = csrf(http, null);
                var registered = send(http, "POST", "/api/auth/register", anonymous,
                        Map.of("email", "plain-" + UUID.randomUUID() + "@example.test", "password", "first-password-123"));
                assertEquals(201, registered.status);
                var session = csrf(http, registered.cookie);
                assertFalse(send(http, "GET", "/api/me", session, null).body.path("emailVerified").asBoolean());
                assertError(send(http, "POST", "/api/auth/email/resend", session, null), 404, "MAIL_DISABLED");
                assertError(send(http, "POST", "/api/auth/password/forgot", csrf(http, null),
                        Map.of("email", "x@example.test")), 404, "MAIL_DISABLED");
            }
        }
    }

    abstract static class Client {
        @LocalServerPort int port;
        @Autowired ObjectMapper json;

        Session csrf(HttpClient http, String cookie) throws Exception {
            var response = send(http, "GET", "/api/auth/csrf", cookie == null ? null : new Session(cookie, null), null);
            assertEquals(200, response.status);
            return new Session(cookie == null ? response.cookie : cookie, response.body.path("token").asText());
        }

        Reply send(HttpClient http, String method, String path, Session session, Object data) throws Exception {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(5));
            if (session != null && session.cookie != null) request.header("Cookie", session.cookie);
            if (session != null && session.csrf != null) request.header(Sessions.HEADER, session.csrf);
            if (data != null) request.header("Content-Type", "application/json");
            var response = http.send(request.method(method, data == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(data))).build(), HttpResponse.BodyHandlers.ofString());
            return new Reply(response.statusCode(), response.body().isEmpty() ? json.nullNode() : json.readTree(response.body()),
                    response.headers().firstValue("Set-Cookie").map(header -> header.split(";", 2)[0]).orElse(null));
        }

        static void assertError(Reply reply, int status, String code) {
            assertEquals(status, reply.status, reply.body::toString);
            assertEquals(code, reply.body.path("code").asText(), reply.body::toString);
        }
    }

    record Session(String cookie, String csrf) {}
    record Reply(int status, JsonNode body, String cookie) {}
}
