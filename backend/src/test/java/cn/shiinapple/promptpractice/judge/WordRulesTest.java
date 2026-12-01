package cn.shiinapple.promptpractice.judge;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.StringNode;

import static org.assertj.core.api.Assertions.assertThat;

/** Boundaries of the word-list text assertions used by the published lesson packs. */
class WordRulesTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static String status(String rule, String text) {
        return Rules.check(StringNode.valueOf(text), JSON.readTree(rule.replace("'", "\""))).status();
    }

    @Test
    void sentenceCountSplitsOnPunctuationAndNewlinesAndIgnoresEmptyParts() {
        String one = "{'id':'a','op':'sentenceCount','equals':1}";
        assertThat(status(one, "")).isEqualTo("FAIL");
        assertThat(status(one, "一句话。")).isEqualTo("PASS");
        assertThat(status(one, "一句话")).isEqualTo("PASS");
        assertThat(status(one, "一句话。！")).isEqualTo("PASS");
        assertThat(status(one, "第一句。第二句")).isEqualTo("FAIL");
        assertThat(status(one, "first!\nsecond")).isEqualTo("FAIL");
    }

    @Test
    void maxCharsCountsCodePointsWithoutWhitespace() {
        String forty = "{'id':'a','op':'maxChars','max':40}";
        assertThat(status(forty, "字".repeat(40))).isEqualTo("PASS");
        assertThat(status(forty, "字".repeat(41))).isEqualTo("FAIL");
        assertThat(status(forty, "字 ".repeat(40) + "\n")).isEqualTo("PASS");
        assertThat(status(forty, "😀".repeat(40))).isEqualTo("PASS");
    }

    @Test
    void containsAllAndNotContainsHonorCaseInsensitive() {
        assertThat(status("{'id':'a','op':'containsAll','words':['Alpha','beta']}", "alpha beta")).isEqualTo("FAIL");
        assertThat(status("{'id':'a','op':'containsAll','words':['Alpha','beta'],'caseInsensitive':true}", "alpha BETA"))
                .isEqualTo("PASS");
        String forbidden = "{'id':'a','op':'notContains','words':['Secret']}";
        assertThat(status(forbidden, "a secret")).isEqualTo("PASS");
        assertThat(status(forbidden, "a Secret")).isEqualTo("FAIL");
        assertThat(status(forbidden.replace("]}", "],'caseInsensitive':true}"), "a secret")).isEqualTo("FAIL");
        assertThat(status(forbidden, "")).isEqualTo("PASS");
    }

    @Test
    void containsInOrderContinuesAfterEachMatch() {
        String rule = "{'id':'a','op':'containsInOrder','words':['决定','待办']}";
        assertThat(status(rule, "决定 A，待办 B")).isEqualTo("PASS");
        assertThat(status(rule, "待办 B，决定 A")).isEqualTo("FAIL");
        assertThat(status("{'id':'a','op':'containsInOrder','words':['ab','bc']}", "abc")).isEqualTo("FAIL");
    }

    @Test
    void linePrefixesMatchLaterLinesInOrderAndSkipOthers() {
        String rule = "{'id':'a','op':'linePrefixesInOrder','words':['决定：','待办：']}";
        assertThat(status(rule, "决定：A\n无关\n  待办：B")).isEqualTo("PASS");
        assertThat(status(rule, "待办：B\n决定：A")).isEqualTo("FAIL");
        assertThat(status(rule, "决定：待办：A")).isEqualTo("FAIL");
    }

    @Test
    void uniqueLinesNeedsAtLeastOneDistinctNonEmptyLine() {
        String rule = "{'id':'a','op':'uniqueLines'}";
        assertThat(status(rule, "")).isEqualTo("FAIL");
        assertThat(status(rule, "a\n b \n\nc")).isEqualTo("PASS");
        assertThat(status(rule, "a\n a ")).isEqualTo("FAIL");
        assertThat(status(rule, "a\nA")).isEqualTo("PASS");
    }
}
