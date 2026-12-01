package cn.shiinapple.promptpractice.auth;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.Objects;

import cn.shiinapple.promptpractice.practice.ApiInput;
import cn.shiinapple.promptpractice.practice.PracticeError;
import cn.shiinapple.promptpractice.problem.ProblemCatalog;
import cn.shiinapple.promptpractice.problem.ProblemPresentation;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Conditional(PresentationAdminController.Configured.class)
class PresentationAdminController {
    private static final String ENV_TOKEN = "PROMPTPRACTICE_ADMIN_TOKEN";
    private static final String TOKEN_PROPERTY = "promptpractice.admin.token";
    private static final String BEARER = "Bearer ";

    private final ProblemCatalog catalog;
    private final ProblemPresentation presentation;
    private final byte[] token;

    PresentationAdminController(ProblemCatalog catalog, ProblemPresentation presentation, Environment environment) {
        this.catalog = catalog;
        this.presentation = presentation;
        this.token = Objects.requireNonNull(configuredToken(environment)).getBytes(StandardCharsets.UTF_8);
    }

    void requireToken(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith(BEARER)
                || !MessageDigest.isEqual(token, header.substring(BEARER.length()).getBytes(StandardCharsets.UTF_8))) {
            throw new PracticeError(401, "AUTH_REQUIRED");
        }
    }

    @PutMapping(path = "/api/admin/problems/{problemId}/presentation", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Long> update(HttpServletRequest request, @PathVariable String problemId,
            @RequestParam(required = false) String locale, @RequestParam(required = false) String version)
            throws IOException {
        String language = ApiInput.requireLocale(Objects.requireNonNullElse(locale, "zh-CN"));
        if (request.getContentLengthLong() > ApiInput.MAX_SLOT_REQUEST_BYTES) {
            throw new PracticeError(400, "PAYLOAD_TOO_LARGE");
        }
        var pack = catalog.readPublished(problemId, ApiInput.problemVersion(version)).pack();
        var summary = presentation.update(pack, language, request.getInputStream(), Sessions.owner(request), "api");
        return Map.of("presentationVersion", summary.presentationVersion());
    }

    private static String configuredToken(Environment environment) {
        // Resolve the Spring property from the exact environment variable only.
        var sources = ((ConfigurableEnvironment) environment).getPropertySources();
        if (!(sources.get("systemEnvironment") instanceof SystemEnvironmentPropertySource source)) return null;
        Object value = source.getSource().get(ENV_TOKEN);
        if (!(value instanceof String text) || text.isBlank()) return null;
        var exact = new SystemEnvironmentPropertySource("presentationAdminEnvironment", Map.of(ENV_TOKEN, text));
        return (String) exact.getProperty(TOKEN_PROPERTY);
    }

    static final class Configured implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return configuredToken(context.getEnvironment()) != null;
        }
    }
}
