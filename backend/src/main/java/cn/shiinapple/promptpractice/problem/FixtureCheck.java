package cn.shiinapple.promptpractice.problem;

import java.util.ArrayList;
import java.util.List;

import cn.shiinapple.promptpractice.judge.JudgeService;
import cn.shiinapple.promptpractice.problem.ProblemPackages.ProblemPack;
import tools.jackson.databind.JsonNode;

/**
 * Runs every fixture of a package through the judge and compares verdict, failed check IDs and,
 * when the fixture states one, the score. Used by the content tests and by admin preview/publish.
 */
public final class FixtureCheck {
    private FixtureCheck() {
    }

    public record Outcome(String caseId, String fixtureId, String expectedVerdict, String actualVerdict,
                          List<String> expectedFailures, List<String> actualFailures,
                          Integer expectedScore, int actualScore, boolean ok) {
    }

    public static List<Outcome> run(JudgeService judge, ProblemPack pack) {
        var outcomes = new ArrayList<Outcome>();
        var mode = JudgeService.OutputMode.of(pack.problem());
        for (var item : pack.cases()) {
            for (JsonNode fixture : item.fixtures()) {
                var grade = judge.judge(fixture.path("rawOutput").stringValue(), mode, pack.schema(),
                        item.assertions(), item.definition().path("references"));
                List<String> failures = "WRONG_ANSWER".equals(grade.verdict()) ? grade.checks().stream()
                        .filter(check -> "FAIL".equals(check.status())).map(JudgeService.Check::id).sorted().toList()
                        : List.of();
                List<String> expected = fixture.path("failedCheckIds").valueStream()
                        .map(JsonNode::stringValue).sorted().toList();
                Integer score = fixture.has("score") ? fixture.path("score").intValue() : null;
                String verdict = fixture.path("verdict").stringValue();
                boolean ok = verdict.equals(grade.verdict()) && expected.equals(failures)
                        && (score == null || score == grade.score());
                outcomes.add(new Outcome(item.caseId(), fixture.path("id").stringValue(), verdict, grade.verdict(),
                        expected, failures, score, grade.score(), ok));
            }
        }
        return outcomes;
    }

    /** A package needs at least one passing and one failing fixture so its rules are known to bite. */
    public static boolean covers(List<Outcome> outcomes) {
        return outcomes.stream().anyMatch(item -> "PASSED".equals(item.expectedVerdict()))
                && outcomes.stream().anyMatch(item -> !"PASSED".equals(item.expectedVerdict()));
    }
}
