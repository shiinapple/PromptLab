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

/**
 * 邮箱验证与找回密码。
 *
 * <p>流程：issue() 生成随机令牌，只把 SHA-256 存进 email_tokens，把明文放进邮件链接；
 * 用户打开链接后前端回传令牌，consume() 按摘要查找并删除（单次使用），再执行验证或改密。
 * 有效期、冷却时间和邮件文案都集中在本类顶部，改动时只需改这里。
 */
@Service
class EmailFlows {
    static final Duration VERIFY_TTL = Duration.ofHours(24);
    static final Duration RESET_TTL = Duration.ofMinutes(30);
    /** At most one email of each kind per account per cooldown, whoever asks. */
    static final Duration COOLDOWN = Duration.ofSeconds(60);
    private static final String VERIFY = "VERIFY_EMAIL";
    private static final String RESET = "RESET_PASSWORD";

    /** 邮件文案（中英双语，一封邮件同时包含两种语言）；%s 是链接。 */
    private static final String VERIFY_SUBJECT = "PromptLab：验证你的邮箱 / Verify your email";
    private static final String VERIFY_BODY = """
            打开下面的链接完成邮箱验证（24 小时内有效）：
            Open this link to verify your email (valid for 24 hours):

            %s

            如果不是你注册的，忽略这封邮件即可。
            If you did not create this account, ignore this email.
            """;
    private static final String RESET_SUBJECT = "PromptLab：重置密码 / Reset your password";
    private static final String RESET_BODY = """
            打开下面的链接设置新密码（30 分钟内有效，只能使用一次）：
            Open this link to choose a new password (valid for 30 minutes, single use):

            %s

            如果不是你本人操作，忽略这封邮件即可，密码不会改变。
            If you did not ask for this, ignore this email; your password stays the same.
            """;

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
        issue(userId, VERIFY, VERIFY_TTL).ifPresent(token ->
                mailer.send(target.get(), VERIFY_SUBJECT, VERIFY_BODY.formatted(link("verify", token))));
    }

    /** Always succeeds silently so the response does not reveal whether the address is registered. */
    void requestReset(String email) {
        requireEnabled();
        String normalized = Accounts.normalizeEmail(email);
        var userId = jdbc.sql("SELECT id FROM users WHERE email_normalized = ? AND state = 'ACTIVE'")
                .param(normalized).query(String.class).optional();
        if (userId.isEmpty()) return;
        issue(userId.get(), RESET, RESET_TTL).ifPresent(token ->
                mailer.send(normalized, RESET_SUBJECT, RESET_BODY.formatted(link("reset", token))));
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

    /** 令牌放在 URL 片段里：片段不会发给服务器，也就不会进 Nginx 访问日志。前端读取后会从地址栏移除。 */
    private String link(String kind, String token) {
        return publicUrl + "/#" + kind + "=" + token;
    }

    /**
     * 为账号生成一个新令牌并返回明文；冷却期内已发过同类令牌时返回空（调用方就不发邮件）。
     * 同时顺手清理已过期的令牌，并让同类旧令牌失效。
     */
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

    /** 邮件未启用时，所有邮件接口统一返回 404 MAIL_DISABLED。 */
    private void requireEnabled() {
        if (!enabled) throw new PracticeError(404, "MAIL_DISABLED");
    }

    private static long now() {
        return Instant.now().toEpochMilli();
    }

    /** 数据库里只存令牌的 SHA-256；令牌本身是 256 位随机数，不需要加盐慢哈希。 */
    static String digest(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
