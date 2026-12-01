package cn.shiinapple.promptpractice.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

import cn.shiinapple.promptpractice.common.SqliteWrites;
import cn.shiinapple.promptpractice.practice.PracticeError;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;

/** Email verification and password reset via single-use, expiring links. */
@Service
class EmailFlows {
    static final Duration VERIFY_TTL = Duration.ofHours(24);
    static final Duration RESET_TTL = Duration.ofMinutes(30);
    /** At most one email of each kind per account per cooldown, whoever asks. */
    static final Duration COOLDOWN = Duration.ofSeconds(60);
    private static final String VERIFY = "VERIFY_EMAIL";
    private static final String RESET = "RESET_PASSWORD";

    private final boolean enabled;
    private final String publicUrl;
    private final JdbcClient jdbc;
    private final SqliteWrites writes;
    private final Accounts accounts;
    private final Sessions sessions;
    private final Mailer mailer;
    private final SecureRandom random = new SecureRandom();

    EmailFlows(@Value("${prompt-practice.mail.enabled:false}") boolean enabled,
               @Value("${prompt-practice.public-url:}") String publicUrl,
               JdbcClient jdbc, PlatformTransactionManager transactions,
               Accounts accounts, Sessions sessions, Mailer mailer) {
        String base = publicUrl.strip().replaceAll("/+$", "");
        if (enabled && !base.matches("https?://[^\\s/?#]+(/[^\\s?#]*)?")) {
            throw new IllegalStateException("prompt-practice.mail.enabled=true requires prompt-practice.public-url");
        }
        this.enabled = enabled;
        this.publicUrl = base;
        this.jdbc = jdbc;
        this.writes = new SqliteWrites(transactions, jdbc);
        this.accounts = accounts;
        this.sessions = sessions;
        this.mailer = mailer;
    }

    boolean enabled() {
        return enabled;
    }

    /** Sends a verification link unless the address is already verified or one went out moments ago. */
    void sendVerification(String userId) {
        requireEnabled();
        var target = jdbc.sql("""
                SELECT email_normalized FROM users
                WHERE id = ? AND state = 'ACTIVE' AND email_verified_at IS NULL
                """).param(userId).query(String.class).optional();
        if (target.isEmpty()) return;
        issue(userId, VERIFY, VERIFY_TTL).ifPresent(token -> mailer.send(target.get(),
                "PromptLab：验证你的邮箱 / Verify your email",
                """
                打开下面的链接完成邮箱验证（24 小时内有效）：
                Open this link to verify your email (valid for 24 hours):

                %s/#verify=%s

                如果不是你注册的，忽略这封邮件即可。
                If you did not create this account, ignore this email.
                """.formatted(publicUrl, token)));
    }

    /** Always succeeds silently so the response does not reveal whether the address is registered. */
    void requestReset(String email) {
        requireEnabled();
        String normalized = Accounts.normalizeEmail(email);
        var userId = jdbc.sql("SELECT id FROM users WHERE email_normalized = ? AND state = 'ACTIVE'")
                .param(normalized).query(String.class).optional();
        if (userId.isEmpty()) return;
        issue(userId.get(), RESET, RESET_TTL).ifPresent(token -> mailer.send(normalized,
                "PromptLab：重置密码 / Reset your password",
                """
                打开下面的链接设置新密码（30 分钟内有效，只能使用一次）：
                Open this link to choose a new password (valid for 30 minutes, single use):

                %s/#reset=%s

                如果不是你本人操作，忽略这封邮件即可，密码不会改变。
                If you did not ask for this, ignore this email; your password stays the same.
                """.formatted(publicUrl, token)));
    }

    void verify(String token) {
        requireEnabled();
        String hash = digest(token);
        boolean verified = writes.execute(() -> {
            var userId = consume(hash, VERIFY);
            return userId.isPresent() && jdbc.sql("""
                    UPDATE users SET email_verified_at = COALESCE(email_verified_at, ?)
                    WHERE id = ? AND state = 'ACTIVE'
                    """).params(now(), userId.get()).update() == 1;
        });
        if (!verified) throw new PracticeError(400, "TOKEN_INVALID");
    }

    /** Sets a new password, signs every session of the account out, and counts as proof of the address. */
    void resetPassword(String token, String password) {
        requireEnabled();
        if (!Accounts.validPassword(password)) throw new PracticeError(400, "INVALID_PASSWORD");
        String hash = digest(token);
        String encoded = accounts.encode(password);
        var reset = writes.execute(() -> {
            var userId = consume(hash, RESET);
            if (userId.isEmpty()) return Optional.<String>empty();
            jdbc.sql("DELETE FROM email_tokens WHERE user_id = ? AND purpose = ?").params(userId.get(), RESET).update();
            int updated = jdbc.sql("""
                    UPDATE users SET password_hash = ?, email_verified_at = COALESCE(email_verified_at, ?)
                    WHERE id = ? AND state = 'ACTIVE'
                    """).params(encoded, now(), userId.get()).update();
            return updated == 1 ? userId : Optional.<String>empty();
        });
        if (reset.isEmpty()) throw new PracticeError(400, "TOKEN_INVALID");
        sessions.revoke(reset.get());
    }

    private Optional<String> issue(String userId, String purpose, Duration ttl) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        long now = now();
        boolean issued = writes.execute(() -> {
            jdbc.sql("DELETE FROM email_tokens WHERE expires_at <= ?").param(now).update();
            long latest = jdbc.sql("""
                    SELECT COALESCE(MAX(created_at), 0) FROM email_tokens WHERE user_id = ? AND purpose = ?
                    """).params(userId, purpose).query(Long.class).single();
            if (now - latest < COOLDOWN.toMillis()) return false;
            // A new link replaces older ones of the same kind.
            jdbc.sql("DELETE FROM email_tokens WHERE user_id = ? AND purpose = ?").params(userId, purpose).update();
            jdbc.sql("""
                    INSERT INTO email_tokens(token_hash, user_id, purpose, created_at, expires_at)
                    VALUES (?, ?, ?, ?, ?)
                    """).params(digest(token), userId, purpose, now, now + ttl.toMillis()).update();
            return true;
        });
        return issued ? Optional.of(token) : Optional.empty();
    }

    /** Deletes the token and returns its account when it exists, matches the purpose and has not expired. */
    private Optional<String> consume(String hash, String purpose) {
        var userId = jdbc.sql("""
                SELECT user_id FROM email_tokens WHERE token_hash = ? AND purpose = ? AND expires_at > ?
                """).params(hash, purpose, now()).query(String.class).optional();
        jdbc.sql("DELETE FROM email_tokens WHERE token_hash = ?").param(hash).update();
        return userId;
    }

    private void requireEnabled() {
        if (!enabled) throw new PracticeError(404, "MAIL_DISABLED");
    }

    private static long now() {
        return Instant.now().toEpochMilli();
    }

    static String digest(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
