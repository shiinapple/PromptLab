package cn.shiinapple.promptpractice.problem;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import cn.shiinapple.promptpractice.problem.ProblemPackages.ProblemCase;
import cn.shiinapple.promptpractice.problem.ProblemPackages.ProblemPack;
import cn.shiinapple.promptpractice.problem.ProblemPackages.PublishedProblem;
import cn.shiinapple.promptpractice.problem.ProblemPackages.UnknownProblem;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runtime source of problem content. Everything is read from the database; the packaged
 * {@code content/problems} directory is only a seed that {@link ProblemImporter} loads.
 */
@Component
public class ProblemCatalog {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcClient jdbc;
    // Published versions are immutable (enforced by triggers), so cached packs never go stale.
    private final Map<String, ProblemPack> versions = new ConcurrentHashMap<>();

    public ProblemCatalog(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<ProblemPack> loadPublished() {
        return publishedVersions().entrySet().stream()
                .map(entry -> loadVersion(entry.getKey(), entry.getValue()))
                .toList();
    }

    public ProblemPack loadPublished(String problemId) {
        return readPublished(problemId, null).pack();
    }

    public PublishedProblem readPublished(String problemId, Integer requestedVersion) {
        Integer published = problemId == null ? null : jdbc.sql(
                        "SELECT published_version FROM problems WHERE problem_id = :id")
                .param("id", problemId).query(Integer.class).optional().orElse(null);
        if (published == null) throw new UnknownProblem(problemId);
        int version = requestedVersion == null ? published : requestedVersion;
        if (version < 1 || version > published) throw new UnknownProblem(problemId + "/v" + version);
        return new PublishedProblem(loadVersion(problemId, version), published);
    }

    public ProblemPack loadVersion(String problemId, int version) {
        var pack = versions.get(problemId + "/" + version);
        if (pack != null) return pack;
        pack = read(problemId, version);
        versions.put(problemId + "/" + version, pack);
        return pack;
    }

    private Map<String, Integer> publishedVersions() {
        var published = new LinkedHashMap<String, Integer>();
        jdbc.sql("SELECT problem_id, published_version FROM problems ORDER BY problem_id")
                .query(row -> { published.put(row.getString(1), row.getInt(2)); });
        return published;
    }

    private ProblemPack read(String problemId, int version) {
        var head = jdbc.sql("""
                        SELECT content_hash, problem_json, schema_json FROM problem_versions
                        WHERE problem_id = :id AND version = :version AND problem_json IS NOT NULL
                        """).param("id", problemId).param("version", version)
                .query((row, index) -> new String[]{row.getString(1), row.getString(2), row.getString(3)})
                .optional().orElseThrow(() -> new UnknownProblem(problemId + "/v" + version));
        var translations = new LinkedHashMap<String, JsonNode>();
        jdbc.sql("""
                        SELECT locale, text_json FROM problem_version_texts
                        WHERE problem_id = :id AND version = :version ORDER BY locale
                        """).param("id", problemId).param("version", version)
                .query(row -> { translations.put(row.getString(1), parse(row.getString(2))); });
        var cases = jdbc.sql("""
                        SELECT case_id, definition_json, fixtures_json FROM problem_cases
                        WHERE problem_id = :id AND version = :version ORDER BY sort_order
                        """).param("id", problemId).param("version", version)
                .query((row, index) -> new ProblemCase(row.getString(1),
                        parse(row.getString(2)), parse(row.getString(3))))
                .list();
        return new ProblemPack(problemId, version, head[0], parse(head[1]), Map.copyOf(translations),
                head[2] == null ? null : parse(head[2]), List.copyOf(cases));
    }

    private static JsonNode parse(String json) {
        return JSON.readTree(json);
    }
}
