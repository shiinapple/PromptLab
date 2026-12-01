package cn.shiinapple.promptpractice.admin;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;

import cn.shiinapple.promptpractice.common.SqliteWrites;
import cn.shiinapple.promptpractice.practice.PracticeError;
import cn.shiinapple.promptpractice.problem.ProblemCatalog;
import cn.shiinapple.promptpractice.problem.ProblemPackages;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Storage for admin drafts. A draft is the full file set of the problem's next version
 * ({@code problem.json}, {@code schema.json}, {@code i18n/*}, {@code cases/*}, {@code fixtures/*}),
 * saved with a revision number so two editors cannot silently overwrite each other.
 */
@Component
class ProblemDrafts {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern VERSION = Pattern.compile("(\"version\"\\s*:\\s*)[0-9]+");
    private static final TypeReference<TreeMap<String, String>> FILES = new TypeReference<>() { };

    private final JdbcClient jdbc;
    private final SqliteWrites write;
    private final ProblemCatalog catalog;
    private final Clock clock = Clock.systemUTC();

    ProblemDrafts(JdbcClient jdbc, PlatformTransactionManager transactions, ProblemCatalog catalog) {
        this.jdbc = jdbc;
        this.write = new SqliteWrites(transactions, jdbc);
        this.catalog = catalog;
    }

    record Draft(String problemId, int version, Map<String, String> files, int revision, String updatedAt) {
    }

    record Summary(String problemId, Integer publishedVersion, String title, Integer draftRevision) {
    }

    /** Every published problem plus drafts of problems that are not published yet. */
    List<Summary> list() {
        var drafts = new LinkedHashMap<String, Integer>();
        jdbc.sql("SELECT problem_id, revision FROM problem_drafts ORDER BY problem_id")
                .query(row -> { drafts.put(row.getString(1), row.getInt(2)); });
        var items = new ArrayList<Summary>();
        for (var pack : catalog.loadPublished()) {
            items.add(new Summary(pack.problemId(), pack.version(),
                    pack.translations().get("zh-CN").path("title").stringValue(""), drafts.remove(pack.problemId())));
        }
        drafts.forEach((id, revision) -> items.add(new Summary(id, null, "", revision)));
        items.sort((left, right) -> left.problemId().compareTo(right.problemId()));
        return items;
    }

    Optional<Draft> read(String problemId) {
        return jdbc.sql("SELECT version, files_json, revision, updated_at FROM problem_drafts WHERE problem_id = :id")
                .param("id", problemId)
                .query((row, index) -> new Draft(problemId, row.getInt(1), parse(row.getString(2)), row.getInt(3),
                        Instant.ofEpochMilli(row.getLong(4)).toString()))
                .optional();
    }

    /**
     * The draft if one exists, otherwise an unsaved starting point (revision 0): the latest version's
     * files with the version number bumped, or a minimal template for a new problem ID.
     */
    Draft readOrStart(String problemId) {
        return read(problemId).orElseGet(() -> {
            int latest = latestVersion(problemId);
            int next = latest + 1;
            var files = latest == 0 ? Template.files(problemId) : filesOf(problemId, latest);
            files.put("problem.json", bumpVersion(files.get("problem.json"), next));
            return new Draft(problemId, next, files, 0, null);
        });
    }

    /** Saves when {@code revision} matches the stored one (0 creates the draft); returns the new draft. */
    Draft save(String problemId, Map<String, String> files, int revision) {
        return write.execute(() -> {
            long now = clock.millis();
            int version = latestVersion(problemId) + 1;
            int rows = revision == 0
                    ? jdbc.sql("""
                            INSERT INTO problem_drafts(problem_id, version, files_json, revision, updated_at)
                            VALUES (:id, :version, :files, 1, :now) ON CONFLICT DO NOTHING
                            """).param("id", problemId).param("version", version).param("files", JSON.writeValueAsString(files))
                            .param("now", now).update()
                    : jdbc.sql("""
                            UPDATE problem_drafts SET files_json = :files, version = :version,
                                revision = revision + 1, updated_at = :now
                            WHERE problem_id = :id AND revision = :revision
                            """).param("id", problemId).param("version", version).param("files", JSON.writeValueAsString(files))
                            .param("now", now).param("revision", revision).update();
            if (rows == 0) throw new PracticeError(409, "DRAFT_REVISION_CONFLICT");
            return read(problemId).orElseThrow();
        });
    }

    /** Removes the draft; used on discard and, inside the publish transaction, after publishing. */
    void delete(String problemId) {
        jdbc.sql("DELETE FROM problem_drafts WHERE problem_id = :id").param("id", problemId).update();
    }

    /** Exact files of a published version: the stored bytes for admin-published versions, otherwise re-serialized. */
    Map<String, String> filesOf(String problemId, int version) {
        return jdbc.sql("SELECT files_json FROM problem_version_files WHERE problem_id = :id AND version = :version")
                .param("id", problemId).param("version", version).query(String.class).optional()
                .map(ProblemDrafts::parse)
                .orElseGet(() -> new TreeMap<>(ProblemPackages.toFiles(catalog.loadVersion(problemId, version))));
    }

    int latestVersion(String problemId) {
        return jdbc.sql("SELECT coalesce(max(version), 0) FROM problem_versions WHERE problem_id = :id")
                .param("id", problemId).query(Integer.class).single();
    }

    static String serialize(Map<String, String> files) {
        return JSON.writeValueAsString(files);
    }

    private static Map<String, String> parse(String json) {
        return JSON.readValue(json, FILES);
    }

    // Keeps the author's formatting when possible; falls back to pretty-printing if the file is not plain JSON text.
    private static String bumpVersion(String problemJson, int version) {
        var matcher = VERSION.matcher(problemJson);
        if (matcher.find()) return matcher.replaceFirst("$1" + version);
        var node = (ObjectNode) JSON.readTree(problemJson);
        node.put("version", version);
        return JSON.writerWithDefaultPrettyPrinter().writeValueAsString(node) + "\n";
    }
}
