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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class AuthController {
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

    @PostMapping(path = "/api/auth/email/verify", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> verifyEmail(HttpServletRequest request) throws IOException {
        var body = ApiInput.read(request, 8192);
        ApiInput.fields(body, Set.of("token"));
        String token = ApiInput.string(body.path("token"), 256);
        limits.emailLink(request.getRemoteAddr());
        mail.verify(token);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping("/api/auth/email/resend")
    ResponseEntity<Void> resendVerification(HttpServletRequest request) {
        limits.emailLink(request.getRemoteAddr());
        mail.sendVerification(Sessions.owner(request));
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping(path = "/api/auth/password/forgot", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> forgotPassword(HttpServletRequest request) throws IOException {
        var body = ApiInput.read(request, 8192);
        ApiInput.fields(body, Set.of("email"));
        String address = ApiInput.string(body.path("email"), 1024);
        limits.emailLink(request.getRemoteAddr());
        mail.requestReset(address);
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping(path = "/api/auth/password/reset", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> resetPassword(HttpServletRequest request) throws IOException {
        var body = ApiInput.read(request, 8192);
        ApiInput.fields(body, Set.of("token", "password"));
        String token = ApiInput.string(body.path("token"), 256);
        String password = ApiInput.string(body.path("password"), 1024);
        limits.emailLink(request.getRemoteAddr());
        mail.resetPassword(token, password);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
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
    record Options(boolean mail) {}

    record Csrf(String token, String headerName) {
        @Override
        public String toString() {
            return "Csrf[redacted]";
        }
    }
}
