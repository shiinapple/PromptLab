package cn.shiinapple.promptpractice.admin;

import java.util.Map;
import java.util.TreeMap;

/** Starting files for a brand-new problem: one plain-text case with a passing and a failing fixture. */
final class Template {
    private Template() {
    }

    static Map<String, String> files(String problemId) {
        var files = new TreeMap<String, String>();
        files.put("problem.json", """
                {
                  "problemId": "%s",
                  "version": 1,
                  "category": "fundamentals",
                  "difficulty": "beginner",
                  "capability": "text",
                  "output": {
                    "mode": "text"
                  },
                  "caseIds": ["case-1"],
                  "slots": {
                    "system": {
                      "requiredVariables": []
                    }
                  },
                  "messages": [
                    { "role": "system", "parts": [{ "type": "slot", "name": "system" }] },
                    { "role": "user", "parts": [{ "type": "caseVariable", "name": "request" }] }
                  ],
                  "requestParamAllowlist": []
                }
                """.formatted(problemId));
        files.put("schema.json", """
                {
                  "$schema": "https://json-schema.org/draft/2020-12/schema",
                  "type": "string"
                }
                """);
        files.put("i18n/zh-CN.json", """
                {
                  "title": "新题目",
                  "description": "在这里写题目说明。",
                  "defaultSlots": {
                    "system": "请回答 yes。"
                  }
                }
                """);
        files.put("i18n/en.json", """
                {
                  "title": "New problem",
                  "description": "Describe the task here.",
                  "defaultSlots": {
                    "system": "Answer yes."
                  }
                }
                """);
        files.put("cases/case-1.json", """
                {
                  "caseId": "case-1",
                  "inputLocale": "en",
                  "variables": {
                    "request": "Is the sky blue?"
                  },
                  "assertions": [
                    { "id": "answer", "op": "equals", "expected": "yes", "normalize": ["trim", "lowercase"] }
                  ]
                }
                """);
        files.put("fixtures/case-1.json", """
                [
                  { "id": "ok", "rawOutput": "yes", "verdict": "PASSED", "failedCheckIds": [] },
                  { "id": "wrong", "rawOutput": "no", "verdict": "WRONG_ANSWER", "failedCheckIds": ["answer"] }
                ]
                """);
        return files;
    }
}
