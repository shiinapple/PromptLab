package cn.shiinapple.promptpractice.auth;

/** Sends one plain-text email. Implementations must not block the caller on network I/O. */
public interface Mailer {
    void send(String to, String subject, String body);
}
