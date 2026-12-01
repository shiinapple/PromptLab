package cn.shiinapple.promptpractice.problem;

import java.nio.file.Path;
import java.time.Clock;
import java.util.List;

import cn.shiinapple.promptpractice.common.SqliteWrites;
import cn.shiinapple.promptpractice.problem.ProblemPackages.ProblemPack;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Imports validated problem packages into the database. On startup it imports the packages
 * bundled with the build; operators can import another directory with {@code --ops import-problems DIR}.
 * Existing versions must match byte for byte (same content hash); published versions never move back.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ProblemImporter implements ApplicationRunner {
    private final JdbcClient jdbc;
    private final SqliteWrites write;
    private final Clock clock;
    private final boolean importOnStartup;

    ProblemImporter(JdbcClient jdbc, PlatformTransactionManager transactions,
            @Value("${prompt-practice.content.import-on-startup:true}") boolean importOnStartup) {
        this.jdbc = jdbc;
        this.write = new SqliteWrites(transactions, jdbc);
        this.clock = Clock.systemUTC();
        this.importOnStartup = importOnStartup;
    }

    @Override
    public void run(ApplicationArguments args) {
        // Disabled only by tests that stop Flyway at an older schema version.
        if (!importOnStartup) return;
        importFrom(new ProblemPackages(new DefaultResourceLoader()));
        Integer incomplete = jdbc.sql("SELECT count(*) FROM problem_versions WHERE problem_json IS NULL")
                .query(Integer.class).single();
        if (incomplete > 0) throw new IllegalStateException("Previously registered problem version is unavailable");
    }

    public Result importDirectory(Path directory) {
        return importFrom(new ProblemPackages(new DefaultResourceLoader(),
                directory.toAbsolutePath().normalize().toUri().toString()));
    }

    Result importFrom(ProblemPackages source) {
        // Lint and hash every package before touching the database.
        List<ProblemPack> packs = source.loadReleasedVersions();
        var releases = source.releases();
        return write.execute(() -> {
            long now = clock.millis();
            int added = 0;
            for (var pack : packs) {
                if (save(pack, now)) added++;
            }
            for (var release : releases.entrySet()) {
                var pack = packs.stream().filter(item -> item.problemId().equals(release.getKey())
                        && item.version() == release.getValue()).findFirst().orElseThrow();
                var problem = pack.problem();
                jdbc.sql("""
                        INSERT INTO problems(problem_id, published_version, category, difficulty, capability, updated_at)
                        VALUES (:id, :version, :category, :difficulty, :capability, :now)
                        ON CONFLICT (problem_id) DO UPDATE SET
                            published_version = excluded.published_version,
                            category = excluded.category,
                            difficulty = excluded.difficulty,
                            capability = excluded.capability,
                            updated_at = excluded.updated_at
                        WHERE excluded.published_version > problems.published_version
                        """).param("id", pack.problemId()).param("version", pack.version())
                        .param("category", problem.path("category").stringValue(""))
                        .param("difficulty", problem.path("difficulty").stringValue(""))
                        .param("capability", problem.path("capability").stringValue(""))
                        .param("now", now).update();
            }
            return new Result(packs.size(), added);
        });
    }

    private boolean save(ProblemPack pack, long now) {
        String id = pack.problemId();
        int version = pack.version();
        int inserted = jdbc.sql("""
                INSERT INTO problem_versions(problem_id, version, content_hash, published_at, problem_json, schema_json)
                VALUES (:id, :version, :hash, :now, :problem, :schema) ON CONFLICT DO NOTHING
                """).param("id", id).param("version", version).param("hash", pack.contentHash())
                .param("now", now).param("problem", pack.problem().toString())
                .param("schema", schemaText(pack)).update();
        var stored = jdbc.sql("""
                SELECT content_hash, problem_json IS NULL FROM problem_versions
                WHERE problem_id = :id AND version = :version
                """).param("id", id).param("version", version)
                .query((row, index) -> new Object[]{row.getString(1), row.getBoolean(2)}).single();
        if (!pack.contentHash().equals(stored[0])) {
            throw new IllegalStateException("Published problem bytes changed: " + id + "/v" + version);
        }
        if ((Boolean) stored[1]) {
            // Rows registered before content moved into the database only held the hash.
            jdbc.sql("""
                    UPDATE problem_versions SET problem_json = :problem, schema_json = :schema
                    WHERE problem_id = :id AND version = :version
                    """).param("id", id).param("version", version).param("problem", pack.problem().toString())
                    .param("schema", schemaText(pack)).update();
        }
        for (var text : pack.translations().entrySet()) {
            jdbc.sql("""
                    INSERT INTO problem_version_texts(problem_id, version, locale, text_json)
                    VALUES (:id, :version, :locale, :text) ON CONFLICT DO NOTHING
                    """).param("id", id).param("version", version).param("locale", text.getKey())
                    .param("text", text.getValue().toString()).update();
        }
        var caseIds = jdbc.sql("SELECT case_id FROM problem_cases WHERE problem_id = :id AND version = :version")
                .param("id", id).param("version", version).query(String.class).set();
        if (!pack.cases().stream().map(ProblemPackages.ProblemCase::caseId).toList().containsAll(caseIds)) {
            throw new IllegalStateException("Published problem cases changed: " + id + "/v" + version);
        }
        int order = 0;
        for (var problemCase : pack.cases()) {
            jdbc.sql("""
                    INSERT INTO problem_cases(problem_id, version, case_id, sort_order, definition_json, fixtures_json)
                    VALUES (:id, :version, :caseId, :order, :definition, :fixtures)
                    ON CONFLICT (problem_id, version, case_id) DO UPDATE SET
                        sort_order = excluded.sort_order,
                        definition_json = excluded.definition_json,
                        fixtures_json = excluded.fixtures_json
                    WHERE problem_cases.definition_json IS NULL
                    """).param("id", id).param("version", version).param("caseId", problemCase.caseId())
                    .param("order", order++).param("definition", problemCase.definition().toString())
                    .param("fixtures", problemCase.fixtures().toString()).update();
        }
        return inserted == 1;
    }

    // Text packs without schema.json store NULL.
    private static String schemaText(ProblemPack pack) {
        return pack.schema() == null ? null : pack.schema().toString();
    }

    public record Result(int versions, int added) {
    }
}
