package cn.shiinapple.promptpractice.practice;

import java.util.HashSet;
import java.util.Set;

import tools.jackson.databind.JsonNode;

record ClientJudgement(String verdict, JsonNode checks) {
    private static final Set<String> VERDICTS = Set.of("PASSED", "FORMAT_ERROR", "WRONG_ANSWER");
    private static final Set<String> FIELDS = Set.of("verdict", "checks");
    private static final Set<String> CHECK_FIELDS = Set.of("id", "path", "status", "code", "expected", "actual");

    static ClientJudgement read(JsonNode node) {
        String verdict = node.path("verdict").stringValue("");
        JsonNode checks = node.path("checks");
        if (!node.isObject() || !FIELDS.containsAll(node.propertyNames()) || !VERDICTS.contains(verdict)
                || !checks.isArray() || checks.size() > 64) {
            throw invalidResult();
        }

        for (JsonNode check : checks) {
            String id = check.path("id").stringValue("");
            String status = check.path("status").stringValue("");
            if (!check.isObject() || !CHECK_FIELDS.containsAll(check.propertyNames()) || id.isBlank()
                    || !("PASS".equals(status) || "FAIL".equals(status))
                    || check.has("path") && !check.path("path").isString()
                    || check.has("code") && !check.path("code").isString()) {
                throw invalidResult();
            }
        }
        return new ClientJudgement(verdict, checks);
    }

    void validate(String outputMode, JsonNode assertions) {
        boolean textOutput = "text".equals(outputMode);
        Set<String> allowed = new HashSet<>();
        for (JsonNode assertion : assertions) {
            allowed.add(assertion.path("id").stringValue());
        }
        boolean jsonPassed = false;
        boolean schemaPassed = false;
        boolean structureFailed = false;
        boolean assertionFailed = false;
        for (JsonNode check : checks) {
            String id = check.path("id").stringValue();
            String status = check.path("status").stringValue();
            boolean passed = "PASS".equals(status);
            switch (id) {
                case "json" -> {
                    if (textOutput) throw invalidResult();
                    jsonPassed |= passed;
                    structureFailed |= !passed;
                }
                case "schema" -> {
                    if (textOutput) throw invalidResult();
                    schemaPassed |= passed;
                    structureFailed |= !passed;
                }
                default -> {
                    if (!allowed.contains(id)) throw invalidResult();
                    assertionFailed |= !passed;
                }
            }
        }
        boolean consistent = switch (verdict) {
            case "PASSED" -> !structureFailed && !assertionFailed;
            case "FORMAT_ERROR" -> structureFailed;
            case "WRONG_ANSWER" -> (textOutput || jsonPassed && schemaPassed) && !structureFailed && assertionFailed;
            default -> false;
        };
        if (!consistent) throw invalidResult();
    }

    private static PracticeError invalidResult() {
        return new PracticeError(422, "INVALID_RESULT");
    }
}
