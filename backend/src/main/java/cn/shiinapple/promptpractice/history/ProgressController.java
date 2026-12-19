package cn.shiinapple.promptpractice.history;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import cn.shiinapple.promptpractice.auth.Sessions;
import cn.shiinapple.promptpractice.problem.ProblemCatalog;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Per-problem progress for the current account on each problem's published version: how many public
 * cases have a passing run and the average of each case's best score. Unarchived runs age out under the
 * retention policy, so progress only reflects runs that still exist.
 */
@RestController
class ProgressController {
    private final JdbcClient jdbc;
    private final ProblemCatalog catalog;

    ProgressController(JdbcClient jdbc, ProblemCatalog catalog) {
        this.jdbc = jdbc;
        this.catalog = catalog;
    }

    record CaseResult(boolean passed, int bestScore, long lastAttemptAt) {
    }

    record Item(String problemId, int version, int casesTotal, int casesPassed, Integer score, int casesAttempted, long lastAttemptAt) {
    }

    @GetMapping("/api/progress")
    Map<String, List<Item>> progress(HttpServletRequest request) {
        String owner = Sessions.owner(request);
        var results = new HashMap<String, CaseResult>();
        jdbc.sql("""
                        SELECT s.problem_id, s.version, s.case_id,
                               MAX(CASE WHEN r.verdict = 'PASSED' THEN 1 ELSE 0 END) AS passed,
                               MAX(COALESCE(r.score, CASE WHEN r.verdict = 'PASSED' THEN 100 ELSE 0 END)) AS best, MAX(r.finished_at) AS last_attempt
                        FROM runs r JOIN prompt_snapshots s ON s.user_id = r.user_id AND s.id = r.snapshot_id
                        WHERE r.user_id = :owner AND r.status = 'COMPLETED'
                        GROUP BY s.problem_id, s.version, s.case_id
                        """).param("owner", owner)
                .query(row -> {
                    results.put(row.getString(1) + "/" + row.getInt(2) + "/" + row.getString(3),
                            new CaseResult(row.getInt(4) == 1, row.getInt(5), row.getLong(6)));
                });
        var items = new ArrayList<Item>();
        for (var pack : catalog.loadPublished()) {
            int passed = 0;
            int scores = 0;
            int attempted = 0;
            long last = 0;
            for (var problemCase : pack.cases()) {
                var result = results.get(pack.problemId() + "/" + pack.version() + "/" + problemCase.caseId());
                if (result == null) continue;
                if (result.passed()) passed++;
                scores += result.bestScore();
                attempted++;
                last = Math.max(last, result.lastAttemptAt());
            }
            int total = pack.cases().size();
            items.add(new Item(pack.problemId(), pack.version(), total, passed,
                    attempted == total ? Math.round((float) scores / total) : null, attempted, last));
        }
        return Map.of("items", items);
    }
}
