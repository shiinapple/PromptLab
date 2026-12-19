package cn.shiinapple.promptpractice.practice;

import java.util.HashSet;
import java.util.Set;

import tools.jackson.databind.JsonNode;

/** Browser-reported practice feedback. Check the envelope against the frozen case, never evaluate its output. */
record ClientGrade(String verdict, int score, JsonNode checks) {
    static ClientGrade read(JsonNode data, JsonNode assertions, boolean json, boolean schema) {
        ApiInput.fields(data, Set.of("verdict", "score", "checks"));
        var verdict = ApiInput.string(data.path("verdict"), 32);
        var score = data.path("score");
        var checks = data.path("checks");
        var remaining = new HashSet<String>();
        if (json) remaining.add("json");
        if (schema) remaining.add("schema");
        assertions.forEach(rule -> remaining.add(rule.path("id").stringValue()));
        require(score.isIntegralNumber() && score.canConvertToInt() && score.intValue() >= 0 && score.intValue() <= 100);
        require(checks.isArray() && !checks.isEmpty() && checks.size() <= remaining.size() + 1);
        require(PracticeRuns.JSON.writeValueAsBytes(checks).length <= 65536);
        boolean warning = false;
        boolean formatError = false;
        boolean failed = false;
        for (var check : checks) {
            ApiInput.fields(check, Set.of("id", "status", "path", "code", "expected", "actual", "dimension"));
            String id = ApiInput.string(check.path("id"), 256);
            String status = ApiInput.string(check.path("status"), 8);
            if (check.has("dimension")) require(Set.of("format", "content", "constraints", "accuracy")
                    .contains(ApiInput.string(check.path("dimension"), 16)));
            if (check.has("path")) ApiInput.string(check.path("path"), 2048);
            if (check.has("code")) ApiInput.string(check.path("code"), 64);
            if ("WARN".equals(status)) {
                require(json && !warning && "format".equals(id));
                warning = true;
                continue;
            }
            require(remaining.remove(id) && ("PASS".equals(status) || "FAIL".equals(status)));
            if ("FAIL".equals(status)) {
                failed = true;
                formatError |= "json".equals(id) || "schema".equals(id);
            }
        }
        if (formatError) require("FORMAT_ERROR".equals(verdict) && score.intValue() == 0);
        else require(remaining.isEmpty() && (failed ? "WRONG_ANSWER".equals(verdict)
                : "PASSED".equals(verdict) && score.intValue() == 100));
        return new ClientGrade(verdict, score.intValue(), checks);
    }

    private static void require(boolean valid) {
        if (!valid) throw new PracticeError(422, "INVALID_RESULT");
    }
}
