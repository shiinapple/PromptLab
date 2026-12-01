package cn.shiinapple.promptpractice.auth;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

/**
 * 根据配置提供 {@link Mailer}：
 * 关闭时给一个不会被调用的占位实现；开启时用 Spring 的 JavaMailSender（spring.mail.*）经 SMTP 发送。
 * 换用其他发信方式（如 HTTP 邮件 API）时，只需替换这里返回的实现。
 */
@Configuration(proxyBeanMethods = false)
class MailConfiguration {
    private static final Logger log = LoggerFactory.getLogger(MailConfiguration.class);

    /** With mail disabled no flow calls the mailer; the bean only exists so callers need no null checks. */
    @Bean(destroyMethod = "")
    Mailer mailer(@Value("${prompt-practice.mail.enabled:false}") boolean enabled,
                  @Value("${prompt-practice.mail.from:}") String from,
                  ObjectProvider<JavaMailSender> senders) {
        if (!enabled) {
            return (to, subject, body) -> { throw new IllegalStateException("Mail is disabled"); };
        }
        JavaMailSender sender = senders.getIfAvailable();
        if (sender == null || from.isBlank()) {
            throw new IllegalStateException(
                    "prompt-practice.mail.enabled=true requires spring.mail.host and prompt-practice.mail.from");
        }
        // One worker keeps SMTP latency out of requests; a short queue sheds load instead of piling up.
        var worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(100),
                Thread.ofPlatform().name("mail-sender").daemon().factory());
        return (to, subject, body) -> {
            var message = new SimpleMailMessage();
            message.setFrom(from);
            message.setTo(to);
            message.setSubject(subject);
            message.setText(body);
            try {
                worker.execute(() -> {
                    try {
                        sender.send(message);
                    } catch (RuntimeException failure) {
                        // The address and link stay out of logs; the token is a credential.
                        log.warn("Sending mail failed: {}", failure.getClass().getSimpleName());
                    }
                });
            } catch (RejectedExecutionException full) {
                log.warn("Mail queue is full; dropped one message");
            }
        };
    }
}
