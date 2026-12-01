package cn.shiinapple.promptpractice.problem;

import tools.jackson.databind.JsonNode;

/**
 * Display names for case assertions. A problem may give each assertion a {@code label} per locale;
 * otherwise the name is derived from the operation, so the frontend never needs problem-specific text.
 */
public final class CheckLabels {
    private CheckLabels() {
    }

    public static String label(JsonNode assertion, String locale) {
        String custom = assertion.path("label").path(locale).stringValue(null);
        if (custom != null && !custom.isBlank()) return custom;
        boolean zh = "zh-CN".equals(locale);
        String path = display(assertion.path("path").stringValue(""));
        String key = display(assertion.path("key").stringValue(""));
        String value = display(assertion.path("value").stringValue(""));
        return switch (assertion.path("op").stringValue("")) {
            case "arraySize" -> zh ? "数组项数 " + path : "Item count of " + path;
            case "uniqueBy" -> zh ? path + " 中 " + key + " 不重复" : "Unique " + key + " in " + path;
            case "mapEquals" -> zh ? "按 " + key + " 核对 " + value : value + " by " + key;
            default -> assertion.path("id").stringValue("");
        };
    }

    private static String display(String pointer) {
        return pointer.isEmpty() ? "/" : pointer;
    }
}
