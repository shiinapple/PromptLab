package cn.shiinapple.promptpractice.auth;

import java.net.http.HttpClient;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** Account settings: display name, password and email changes, with and without the mail feature. */
class AccountSettingsIntegrationTest {
    private static final String PASSWORD = "first-password-123";

    @Nested
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
    @DirtiesContext
    class MailDisabled extends EmailFlowsIntegrationTest.Client {
        @TempDir static Path directory;

        @DynamicPropertySource
        static void properties(DynamicPropertyRegistry registry) {
            registry.add("prompt-practice.database.path", () -> directory.resolve("settings.sqlite3").toString());
        }

        @Test
        void editsTheDisplayNameWithValidation() throws Exception {
            try (var http = HttpClient.newHttpClient()) {
                var session = register(http, "name-" + UUID.randomUUID() + "@example.test");
                assertTrue(send(http, "GET", "/api/me", session, null).body().path("displayName").isNull());

                var saved = send(http, "PATCH", "/api/me", session, Map.of("displayName", "  小林 "));
                assertEquals(200, saved.status());
                assertEquals("小林", saved.body().path("displayName").asText());
                assertEquals("小林", send(http, "GET", "/api/me", session, null).body().path("displayName").asText());

                assertError(send(http, "PATCH", "/api/me", session, Map.of("displayName", "a".repeat(41))), 400, "INVALID_PROFILE");
                assertError(send(http, "PATCH", "/api/me", session, Map.of("displayName", "bad\nname")), 400, "INVALID_PROFILE");
                assertError(send(http, "PATCH", "/api/me", session, Map.of("displayName", "x", "email", "y@example.test")), 400, "UNKNOWN_FIELD");

                assertTrue(send(http, "PATCH", "/api/me", session, Map.of("displayName", "")).body().path("displayName").isNull());
                // Anonymous callers and callers without the CSRF header are rejected.
                assertError(send(http, "PATCH", "/api/me", null, Map.of("displayName", "x")), 401, "AUTH_REQUIRED");
                assertError(send(http, "PATCH", "/api/me", new EmailFlowsIntegrationTest.Session(session.cookie(), null),
                        Map.of("displayName", "x")), 403, "CSRF_INVALID");
            }
        }

        @Test
        void changesThePasswordAfterCheckingTheCurrentOneAndSignsOtherDevicesOut() throws Exception {
            try (var http = HttpClient.newHttpClient()) {
                String email = "pw-" + UUID.randomUUID() + "@example.test";
                var first = register(http, email);
                var second = signIn(http, email, PASSWORD);

                assertError(send(http, "POST", "/api/me/password", first,
                        Map.of("currentPassword", "wrong-password-123", "newPassword", "second-password-456")), 401, "INVALID_CREDENTIALS");
                assertError(send(http, "POST", "/api/me/password", first,
                        Map.of("currentPassword", PASSWORD, "newPassword", "short")), 400, "INVALID_PROFILE");

                assertEquals(204, send(http, "POST", "/api/me/password", first,
                        Map.of("currentPassword", PASSWORD, "newPassword", "second-password-456")).status());
                // The session that changed it stays signed in; the other device is signed out.
                assertEquals(200, send(http, "GET", "/api/me", first, null).status());
                assertError(send(http, "GET", "/api/me", second, null), 401, "AUTH_REQUIRED");

                var anonymous = csrf(http, null);
                assertError(send(http, "POST", "/api/auth/login", anonymous, Map.of("email", email, "password", PASSWORD)),
                        401, "INVALID_CREDENTIALS");
                assertEquals(204, send(http, "POST", "/api/auth/login", anonymous,
                        Map.of("email", email, "password", "second-password-456")).status());
            }
        }

        @Test
        void changesTheEmailAndKeepsAddressesUnique() throws Exception {
            try (var http = HttpClient.newHttpClient()) {
                String taken = "taken-" + UUID.randomUUID() + "@example.test";
                register(http, taken);
                String email = "move-" + UUID.randomUUID() + "@example.test";
                var session = register(http, email);

                assertError(send(http, "POST", "/api/me/email", session, Map.of("email", taken.toUpperCase(), "password", PASSWORD)),
                        409, "EMAIL_ALREADY_EXISTS");
                assertError(send(http, "POST", "/api/me/email", session, Map.of("email", "new@example.test", "password", "wrong-password-123")),
                        401, "INVALID_CREDENTIALS");
                assertError(send(http, "POST", "/api/me/email", session, Map.of("email", "not-an-address", "password", PASSWORD)),
                        400, "INVALID_PROFILE");

                String next = "Next-" + UUID.randomUUID() + "@Example.test";
                var changed = send(http, "POST", "/api/me/email", session, Map.of("email", next, "password", PASSWORD));
                assertEquals(200, changed.status());
                assertEquals(Accounts.normalizeEmail(next), changed.body().path("email").asText());
                assertFalse(changed.body().path("emailVerified").asBoolean());
                // The old address is free again and the new one signs in.
                var anonymous = csrf(http, null);
                assertEquals(204, send(http, "POST", "/api/auth/login", anonymous, Map.of("email", next, "password", PASSWORD)).status());
                assertEquals(200, send(http, "POST", "/api/me/email", session, Map.of("email", email, "password", PASSWORD)).status());
            }
        }

        private EmailFlowsIntegrationTest.Session register(HttpClient http, String email) throws Exception {
            var anonymous = csrf(http, null);
            var registered = send(http, "POST", "/api/auth/register", anonymous, Map.of("email", email, "password", PASSWORD));
            assertEquals(201, registered.status());
            return csrf(http, registered.cookie());
        }

        private EmailFlowsIntegrationTest.Session signIn(HttpClient http, String email, String password) throws Exception {
            var anonymous = csrf(http, null);
            var reply = send(http, "POST", "/api/auth/login", anonymous, Map.of("email", email, "password", password));
            assertEquals(204, reply.status());
            return csrf(http, reply.cookie());
        }
    }

    @Nested
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
    @DirtiesContext
    class MailEnabled extends EmailFlowsIntegrationTest.Client {
        @TempDir static Path directory;
        @MockitoBean Mailer mailer;
        @Autowired JdbcClient jdbc;

        @DynamicPropertySource
        static void properties(DynamicPropertyRegistry registry) {
            registry.add("prompt-practice.database.path", () -> directory.resolve("settings-mail.sqlite3").toString());
            registry.add("prompt-practice.mail.enabled", () -> "true");
            registry.add("prompt-practice.public-url", () -> "https://lab.example/");
        }

        @Test
        void aNewAddressNeedsVerificationAgainAndOldLinksStopWorking() throws Exception {
            try (var http = HttpClient.newHttpClient()) {
                String email = "mail-" + UUID.randomUUID() + "@example.test";
                var anonymous = csrf(http, null);
                var registered = send(http, "POST", "/api/auth/register", anonymous, Map.of("email", email, "password", PASSWORD));
                var session = csrf(http, registered.cookie());
                verify(mailer, times(1)).send(eq(email), anyString(), anyString());
                assertEquals(1, jdbc.sql("SELECT COUNT(*) FROM email_tokens").query(Integer.class).single());

                assertEquals(202, send(http, "POST", "/api/auth/password/forgot", csrf(http, null),
                        Map.of("email", email)).status());
                assertEquals(1, jdbc.sql("SELECT COUNT(*) FROM email_tokens WHERE purpose = 'RESET_PASSWORD'")
                        .query(Integer.class).single());
                String updated = "changed-password-123";
                assertEquals(204, send(http, "POST", "/api/me/password", session,
                        Map.of("currentPassword", PASSWORD, "newPassword", updated)).status());
                assertEquals(0, jdbc.sql("SELECT COUNT(*) FROM email_tokens WHERE purpose = 'RESET_PASSWORD'")
                        .query(Integer.class).single());
                assertEquals(1, jdbc.sql("SELECT COUNT(*) FROM email_tokens WHERE purpose = 'VERIFY_EMAIL'")
                        .query(Integer.class).single());

                String next = "next-" + UUID.randomUUID() + "@example.test";
                var changed = send(http, "POST", "/api/me/email", session, Map.of("email", next, "password", updated));
                assertEquals(200, changed.status());
                assertFalse(changed.body().path("emailVerified").asBoolean());
                // Exactly one pending token remains, and the verification mail went to the new address.
                assertEquals(1, jdbc.sql("SELECT COUNT(*) FROM email_tokens WHERE purpose = 'VERIFY_EMAIL'").query(Integer.class).single());
                verify(mailer, times(1)).send(eq(next), anyString(), anyString());
            }
        }
    }
}
