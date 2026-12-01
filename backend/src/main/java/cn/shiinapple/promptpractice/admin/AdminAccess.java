package cn.shiinapple.promptpractice.admin;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import cn.shiinapple.promptpractice.auth.Sessions;
import cn.shiinapple.promptpractice.practice.PracticeError;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Decides who may use the admin API. Admins are listed by email in
 * {@code prompt-practice.admin.emails} (comma separated, env {@code PROMPT_PRACTICE_ADMIN_EMAILS});
 * the list is empty by default, so a fresh deployment has no admin surface at all.
 */
@Component
class AdminAccess {
    private final Set<String> emails;

    AdminAccess(@Value("${prompt-practice.admin.emails:}") String emails) {
        this.emails = Arrays.stream(emails.split(",")).map(String::trim).filter(email -> !email.isEmpty())
                .map(email -> email.toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
    }

    /** The session is already verified by the API interceptor; this only checks the allow-list. */
    void require(HttpServletRequest request) {
        if (!emails.contains(Sessions.email(request).toLowerCase(Locale.ROOT))) {
            throw new PracticeError(403, "FORBIDDEN");
        }
    }
}
