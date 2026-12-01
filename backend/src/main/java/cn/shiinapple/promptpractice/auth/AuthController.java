package cn.shiinapple.promptpractice.auth;

import java.io.IOException;
import java.util.Set;

import cn.shiinapple.promptpractice.practice.ApiInput;
import cn.shiinapple.promptpractice.practice.PracticeError;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * 账号相关接口：CSRF 初始化、登录 / 注册 / 退出、当前用户，以及邮箱验证和找回密码。
 * 访问控制（哪些路径允许匿名）在 {@link ApiAccess} 中统一配置。
 */
@RestController
class AuthController {
    /** 账号类请求正文都很小，统一上限。 */
    private static final int BODY_LIMIT = 8192;
    /** 邮件令牌是 43 字符的 base64url，留出余量。 */
    private static final int TOKEN_LIMIT = 256;

    private final Accounts accounts;
    private final Sessions sessions;
    private final LoginLimits limits;
    private final EmailFlows mail;

    AuthController(Accounts accounts, Sessions sessions, LoginLimits limits, EmailFlows email) {
        this.accounts = accounts;
        this.sessions = sessions;
        this.limits = limits;
        this.mail = email;
    }

    /** 前端据此决定是否显示“忘记密码”和未验证提示。 */
    @GetMapping("/api/auth/options")
    Options options() {
        return new Options(mail.enabled());
    }

    @GetMapping("/api/auth/csrf")
    Csrf csrf(HttpServletRequest request) {
        return new Csrf(sessions.token(request.getSession()), Sessions.HEADER);
    }

    @PostMapping(path = "/api/auth/login", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> login(HttpServletRequest request) throws IOException {
        var body = ApiInput.read(request, 8192);
        ApiInput.fields(body, Set.of("email", "password"));
        String email = Accounts.normalizeEmail(ApiInput.string(body.path("email"), 1024));
        String password = ApiInput.string(body.path("password"), 1024);
        String id = limits.authenticate(accounts, request.getRemoteAddr(), email, password);
        sessions.login(request, id);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping(path = "/api/auth/register", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> register(HttpServletRequest request) throws IOException {
        var body = ApiInput.read(request, 8192);
        ApiInput.fields(body, Set.of("email", "password"));
        String email = ApiInput.string(body.path("email"), 1024);
        String password = ApiInput.string(body.path("password"), 1024);
        limits.register(request.getRemoteAddr());
        String id;
        try {
            id = accounts.create(email, password);
        } catch (IllegalArgumentException invalid) {
            throw new PracticeError(400, "INVALID_REGISTRATION");
        }
        if (mail.enabled()) mail.sendVerification(id);
        sessions.login(request, id);
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).build();
    }

    // ---- 邮箱验证与找回密码：业务逻辑在 EmailFlows，这里只做输入解析和限频 ----

    /** 打开验证链接后调用；不要求登录，链接可能在另一个浏览器打开。 */
    @PostMapping(path = "/api/auth/email/verify", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> verifyEmail(HttpServletRequest request) throws IOException {
        var body = readFields(request, "token");
        limits.emailLink(request.getRemoteAddr());
        mail.verify(ApiInput.string(body.path("token"), TOKEN_LIMIT));
        return noContent();
    }

    /** 已登录用户重新发送验证邮件。 */
    @PostMapping("/api/auth/email/resend")
    ResponseEntity<Void> resendVerification(HttpServletRequest request) {
        limits.emailLink(request.getRemoteAddr());
        mail.sendVerification(Sessions.owner(request));
        return accepted();
    }

    /** 申请重置链接；无论邮箱是否注册都返回 202。 */
    @PostMapping(path = "/api/auth/password/forgot", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> forgotPassword(HttpServletRequest request) throws IOException {
        var body = readFields(request, "email");
        limits.emailLink(request.getRemoteAddr());
        mail.requestReset(ApiInput.string(body.path("email"), 1024));
        return accepted();
    }

    /** 用重置链接设置新密码。 */
    @PostMapping(path = "/api/auth/password/reset", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> resetPassword(HttpServletRequest request) throws IOException {
        var body = readFields(request, "token", "password");
        limits.emailLink(request.getRemoteAddr());
        mail.resetPassword(ApiInput.string(body.path("token"), TOKEN_LIMIT), ApiInput.string(body.path("password"), 1024));
        return noContent();
    }

    @PostMapping("/api/auth/logout")
    ResponseEntity<Void> logout(HttpServletRequest request) {
        Sessions.invalidate(request.getSession(false));
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @GetMapping("/api/me")
    Accounts.Profile me(HttpServletRequest request) {
        return Sessions.profile(request);
    }

    // ---- 账号设置：昵称、密码、邮箱。改密码和邮箱都要再输一次当前密码，并复用登录的限频 ----

    /** 修改昵称；空字符串表示清除。 */
    @PatchMapping(path = "/api/me", consumes = MediaType.APPLICATION_JSON_VALUE)
    Accounts.Profile updateProfile(HttpServletRequest request) throws IOException {
        var body = readFields(request, "displayName");
        String id = Sessions.owner(request);
        accounts.updateDisplayName(id, ApiInput.string(body.path("displayName"), 1024));
        return accounts.active(id).orElseThrow(() -> new PracticeError(401, "AUTH_REQUIRED"));
    }

    /** 修改密码：校验当前密码，成功后其他设备上的会话全部退出。 */
    @PostMapping(path = "/api/me/password", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> changePassword(HttpServletRequest request) throws IOException {
        var body = readFields(request, "currentPassword", "newPassword");
        String id = confirmPassword(request, ApiInput.string(body.path("currentPassword"), 1024));
        accounts.changePassword(id, ApiInput.string(body.path("newPassword"), 1024));
        sessions.revokeOthers(id, request.getSession(false));
        return noContent();
    }

    /** 修改邮箱：校验当前密码；新邮箱先标为未验证，邮件功能开启时同时发验证邮件。 */
    @PostMapping(path = "/api/me/email", consumes = MediaType.APPLICATION_JSON_VALUE)
    Accounts.Profile changeEmail(HttpServletRequest request) throws IOException {
        var body = readFields(request, "email", "password");
        String id = confirmPassword(request, ApiInput.string(body.path("password"), 1024));
        accounts.changeEmail(id, ApiInput.string(body.path("email"), 1024));
        if (mail.enabled()) mail.sendVerification(id);
        return accounts.active(id).orElseThrow(() -> new PracticeError(401, "AUTH_REQUIRED"));
    }

    /** 敏感操作前再验证一次当前密码；错误的密码按登录失败计数，返回 401 INVALID_CREDENTIALS。 */
    private String confirmPassword(HttpServletRequest request, String password) {
        String id = limits.authenticate(accounts, request.getRemoteAddr(), Sessions.email(request), password);
        if (!id.equals(Sessions.owner(request))) throw new PracticeError(401, "INVALID_CREDENTIALS");
        return id;
    }
    /** 读取 JSON 正文并拒绝未列出的字段。 */
    private static JsonNode readFields(HttpServletRequest request, String... allowed) throws IOException {
        var body = ApiInput.read(request, BODY_LIMIT);
        ApiInput.fields(body, Set.of(allowed));
        return body;
    }

    private static ResponseEntity<Void> noContent() {
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    private static ResponseEntity<Void> accepted() {
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).build();
    }

    record Options(boolean mail) {}

    record Csrf(String token, String headerName) {
        @Override
        public String toString() {
            return "Csrf[redacted]";
        }
    }
}
