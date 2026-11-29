package cn.shiinapple.promptpractice.auth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class AccountDeletionController {
    private final Accounts accounts;
    private final Sessions sessions;

    AccountDeletionController(Accounts accounts, Sessions sessions) {
        this.accounts = accounts;
        this.sessions = sessions;
    }

    @PostMapping("/api/account/deletion")
    ResponseEntity<Void> delete(HttpServletRequest request) {
        String userId = Sessions.owner(request);
        accounts.deleteActive(userId);
        sessions.revoke(userId);
        return ResponseEntity.noContent().build();
    }
}
