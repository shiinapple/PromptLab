package cn.shiinapple.promptpractice.problem;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
public class ProblemPresentation {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;

    ProblemPresentation(JdbcClient jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(manager);
    }

    public JsonNode read(ProblemPackages.ProblemPack pack, String locale) {
        var baseline = pack.translations().get(locale);
        return jdbc.sql("""
                SELECT title, description, i18n_json, default_slots_json
                FROM problem_presentation WHERE problem_id = ? AND version = ? AND locale = ?
                """).params(pack.problemId(), pack.version(), locale).query((row, index) -> {
            ObjectNode text = (ObjectNode) baseline.deepCopy();
            String title = row.getString("title");
            String description = row.getString("description");
            String i18n = row.getString("i18n_json");
            String defaults = row.getString("default_slots_json");
            if (title != null) text.put("title", title);
            if (description != null) text.put("description", description);
            if (i18n != null) text.withObjectProperty("i18n").setAll((ObjectNode) JSON.readTree(i18n));
            if (defaults != null) text.set("defaultSlots", JSON.readTree(defaults));
            return (JsonNode) text;
        }).optional().orElse(baseline);
    }

    public Summary update(ProblemPackages.ProblemPack pack, String locale, InputStream input,
                          String operator, String source) throws IOException {
        return update(pack, locale, PresentationUpdate.read(input, pack), operator, source);
    }

    Summary update(ProblemPackages.ProblemPack pack, String locale, PresentationUpdate update,
                   String operator, String source) {
        return transactions.execute(status -> {
            long now = System.currentTimeMillis();
            long revision = jdbc.sql("""
                    INSERT INTO problem_presentation_audit
                        (problem_id, version, locale, fields_json, updated_at, operator, source)
                    SELECT problem_id, version, ?, ?, ?, ?, ?
                    FROM problem_versions WHERE problem_id = ? AND version = ? AND content_hash = ?
                    RETURNING presentation_version
                    """).params(locale, JSON.writeValueAsString(update.fields()), now, operator, source,
                    pack.problemId(), pack.version(), pack.contentHash()).query(Long.class).single();
            jdbc.sql("""
                    INSERT INTO problem_presentation
                        (problem_id, version, locale, title, description, i18n_json, default_slots_json,
                         presentation_version, updated_at, operator)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(problem_id, version, locale) DO UPDATE SET
                        title = coalesce(excluded.title, problem_presentation.title),
                        description = coalesce(excluded.description, problem_presentation.description),
                        i18n_json = CASE WHEN excluded.i18n_json IS NULL THEN problem_presentation.i18n_json
                            ELSE json_patch(coalesce(problem_presentation.i18n_json, '{}'), excluded.i18n_json) END,
                        default_slots_json = coalesce(excluded.default_slots_json, problem_presentation.default_slots_json),
                        presentation_version = excluded.presentation_version,
                        updated_at = excluded.updated_at,
                        operator = excluded.operator
                    """).params(pack.problemId(), pack.version(), locale, update.title(), update.description(),
                    json(update.i18n()), json(update.defaultSlots()), revision, now, operator).update();
            return new Summary(pack.problemId(), pack.version(), locale, revision, update.fields());
        });
    }

    private static String json(JsonNode value) {
        return value == null ? null : value.toString();
    }

    public record Summary(String problemId, int version, String locale, long presentationVersion, List<String> fields) {}
}
