package cn.shiinapple.promptpractice.judge;

import java.util.List;

import cn.shiinapple.promptpractice.judge.JudgeService.OutputMode;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

import static org.assertj.core.api.Assertions.assertThat;

class JudgeRulesTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final JudgeService JUDGE = new JudgeService();
    private static final JsonNode ANY_OBJECT = json("""
            {"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object","required":[],
             "additionalProperties":false,"properties":{"label":{},"items":{},"total":{},"tags":{},"text":{}}}""");
    private static final JsonNode ANY_TEXT = json("""
            {"$schema":"https://json-schema.org/draft/2020-12/schema","type":"string"}""");

    private static JsonNode json(String text) {
        return JSON.readTree(text);
    }

    private static JudgeService.Check one(String output, String rule) {
        var result = JUDGE.judge(output, ANY_OBJECT, json("[" + rule + "]"));
        return result.checks().getLast();
    }

    @Test
    void equalsComparesNumbersByValueAndCanNormalizeText() {
        assertThat(one("{\"total\": 68.50}", "{\"id\":\"t\",\"op\":\"equals\",\"path\":\"/total\",\"expected\":68.5}")
                .status()).isEqualTo("PASS");
        assertThat(one("{\"label\": \"  Positive \"}", """
                {"id":"l","op":"equals","path":"/label","expected":"positive","normalize":["trim","lowercase"]}""")
                .status()).isEqualTo("PASS");
        var fail = one("{\"label\": \"neutral\"}", "{\"id\":\"l\",\"op\":\"equals\",\"path\":\"/label\",\"expected\":\"positive\"}");
        assertThat(fail.code()).isEqualTo("NOT_EQUAL");
        assertThat(one("{}", "{\"id\":\"l\",\"op\":\"equals\",\"path\":\"/label\",\"expected\":\"x\"}").code())
                .isEqualTo("NOT_EQUAL");
    }

    @Test
    void oneOfAcceptsAnyListedValue() {
        String rule = "{\"id\":\"l\",\"op\":\"oneOf\",\"path\":\"/label\",\"expected\":[\"bug\",\"feature\"]}";
        assertThat(one("{\"label\":\"feature\"}", rule).status()).isEqualTo("PASS");
        assertThat(one("{\"label\":\"question\"}", rule).code()).isEqualTo("NOT_ONE_OF");
    }

    @Test
    void setEqualsIgnoresOrderButCountsDuplicates() {
        String rule = "{\"id\":\"s\",\"op\":\"setEquals\",\"path\":\"/tags\",\"expected\":[\"a\",\"b\",\"b\"]}";
        assertThat(one("{\"tags\":[\"b\",\"a\",\"b\"]}", rule).status()).isEqualTo("PASS");
        var fail = one("{\"tags\":[\"b\",\"c\"]}", rule);
        assertThat(fail.code()).isEqualTo("SET_MISMATCH");
        assertThat(fail.expected().toString()).contains("a", "b");
        assertThat(fail.actual().toString()).contains("c");
        assertThat(one("{\"items\":[{\"n\":2},{\"n\":1}]}",
                "{\"id\":\"s\",\"op\":\"setEquals\",\"path\":\"/items\",\"key\":\"/n\",\"expected\":[1,2]}").status())
                .isEqualTo("PASS");
    }

    @Test
    void containsAndNotContainsReportTheOffendingText() {
        var missing = one("{\"text\":\"hello world\"}",
                "{\"id\":\"c\",\"op\":\"contains\",\"path\":\"/text\",\"expected\":[\"hello\",\"moon\"]}");
        assertThat(missing.code()).isEqualTo("MISSING_TEXT");
        assertThat(missing.expected()).isEqualTo(List.of("moon"));
        var forbidden = one("{\"text\":\"I am an AI\"}", """
                {"id":"n","op":"notContains","path":"/text","expected":"as an ai","normalize":["lowercase"]}""");
        assertThat(forbidden.status()).isEqualTo("PASS");
        assertThat(one("{\"text\":\"I am an AI\"}", """
                {"id":"n","op":"notContains","path":"/text","expected":"an ai","normalize":["lowercase"]}""").code())
                .isEqualTo("FORBIDDEN_TEXT");
    }

    @Test
    void lengthCountsCharactersWordsLinesAndItems() {
        assertThat(one("{\"text\":\"月港酒馆\"}", "{\"id\":\"l\",\"op\":\"length\",\"path\":\"/text\",\"max\":4}").status())
                .isEqualTo("PASS");
        assertThat(one("{\"text\":\"one  two\\nthree\"}",
                "{\"id\":\"l\",\"op\":\"length\",\"path\":\"/text\",\"unit\":\"words\",\"min\":3,\"max\":3}").status())
                .isEqualTo("PASS");
        assertThat(one("{\"text\":\"a\\nb\"}",
                "{\"id\":\"l\",\"op\":\"length\",\"path\":\"/text\",\"unit\":\"lines\",\"min\":3}").code())
                .isEqualTo("LENGTH");
        assertThat(one("{\"items\":[1,2]}",
                "{\"id\":\"l\",\"op\":\"length\",\"path\":\"/items\",\"unit\":\"items\",\"min\":1,\"max\":2}").status())
                .isEqualTo("PASS");
    }

    @Test
    void numberRangeAndEachApplyToEveryItem() {
        assertThat(one("{\"total\":10}", "{\"id\":\"r\",\"op\":\"numberRange\",\"path\":\"/total\",\"min\":0,\"max\":9.5}")
                .code()).isEqualTo("RANGE");
        var each = one("{\"items\":[{\"n\":1},{\"n\":12}]}", """
                {"id":"e","op":"each","path":"/items","rule":{"op":"numberRange","path":"/n","max":10}}""");
        assertThat(each.code()).isEqualTo("RANGE");
        assertThat(each.path()).isEqualTo("/items/1/n");
    }

    @Test
    void matchesUsesTheWholeTextAndStopsRunawayPatterns() {
        assertThat(one("{\"text\":\"MH-001\"}", "{\"id\":\"m\",\"op\":\"matches\",\"path\":\"/text\",\"pattern\":\"MH-[0-9]{3}\"}")
                .status()).isEqualTo("PASS");
        assertThat(one("{\"text\":\"x MH-001\"}", "{\"id\":\"m\",\"op\":\"matches\",\"path\":\"/text\",\"pattern\":\"MH-[0-9]{3}\"}")
                .code()).isEqualTo("PATTERN");
        assertThat(Rules.matchesFully("[a-z]+", "abcdef", 1_000)).isTrue();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> Rules.matchesFully("[a-z]+", "a".repeat(100), 10))
                .isInstanceOf(Rules.RegexBudget.class);
    }

    @Test
    void scoreWeighsPassedAssertions() {
        var result = JUDGE.judge("{\"label\":\"bug\",\"total\":3}", ANY_OBJECT, json("""
                [{"id":"a","op":"equals","path":"/label","expected":"bug","weight":3},
                 {"id":"b","op":"equals","path":"/total","expected":4}]"""));
        assertThat(result.verdict()).isEqualTo("WRONG_ANSWER");
        assertThat(result.score()).isEqualTo(75);
        assertThat(JUDGE.judge("nope", ANY_OBJECT, json("[]")).score()).isZero();
        assertThat(JUDGE.judge("{}", ANY_OBJECT, json("[]")).score()).isEqualTo(100);
    }

    @Test
    void textModeJudgesTheRawAnswerWithoutParsingJson() {
        var rules = json("""
                [{"id":"exact","op":"equals","expected":"red"},
                 {"id":"words","op":"length","unit":"words","max":1}]""");
        var pass = JUDGE.judge("red", OutputMode.TEXT, ANY_TEXT, rules, MissingNode.getInstance());
        assertThat(pass.verdict()).isEqualTo("PASSED");
        assertThat(pass.checks()).extracting(JudgeService.Check::id).containsExactly("schema", "exact", "words");
        var fail = JUDGE.judge("Red.", OutputMode.TEXT, ANY_TEXT, rules, MissingNode.getInstance());
        assertThat(fail.verdict()).isEqualTo("WRONG_ANSWER");
        var schema = json("""
                {"$schema":"https://json-schema.org/draft/2020-12/schema","type":"string","maxLength":3}""");
        assertThat(JUDGE.judge("purple", OutputMode.TEXT, schema, json("[]"), MissingNode.getInstance()).verdict())
                .isEqualTo("FORMAT_ERROR");
    }

    @Test
    void lenientModeStripsOneFenceWithAWarning() {
        String fenced = "```json\n{\"label\":\"bug\"}\n```";
        var lenient = JUDGE.judge(fenced, OutputMode.JSON_LENIENT, ANY_OBJECT, json("[]"), MissingNode.getInstance());
        assertThat(lenient.verdict()).isEqualTo("PASSED");
        assertThat(lenient.checks().getFirst().status()).isEqualTo("WARN");
        assertThat(lenient.checks().getFirst().code()).isEqualTo("FENCE_STRIPPED");
        assertThat(JUDGE.judge(fenced, ANY_OBJECT, json("[]")).verdict()).isEqualTo("FORMAT_ERROR");
        assertThat(JUDGE.judge("Sure!\n" + fenced, OutputMode.JSON_LENIENT, ANY_OBJECT, json("[]"),
                MissingNode.getInstance()).verdict()).isEqualTo("FORMAT_ERROR");
    }

    @Test
    void schemaSupportsEnumNumbersAndBounds() {
        var schema = json("""
                {"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object","required":["label","items"],
                 "additionalProperties":false,"properties":{
                   "label":{"type":"string","enum":["bug","feature"]},
                   "items":{"type":"array","minItems":1,"maxItems":2,"items":{"type":"number"}}}}""");
        assertThat(JUDGE.judge("{\"label\":\"bug\",\"items\":[1.5]}", schema, json("[]")).verdict()).isEqualTo("PASSED");
        assertThat(JUDGE.judge("{\"label\":\"other\",\"items\":[1]}", schema, json("[]")).checks().getLast().code())
                .isEqualTo("ENUM");
        assertThat(JUDGE.judge("{\"label\":\"bug\",\"items\":[]}", schema, json("[]")).checks().getLast().code())
                .isEqualTo("ITEMS");
        assertThat(JUDGE.judge("{\"label\":\"bug\",\"items\":[\"1\"]}", schema, json("[]")).checks().getLast().code())
                .isEqualTo("TYPE");
    }

    @Test
    void referenceSimilarityIsReportedButNeverDecidesTheVerdict() {
        var references = json("""
                [{"id":"with","label":{"zh-CN":"有","en":"With"},"output":"{\\"name\\":\\"艾琳\\",\\"open\\":true}"},
                 {"id":"without","label":{"zh-CN":"无","en":"Without"},"output":"{\\"name\\":\\"艾琳\\",\\"open\\":false}"}]""");
        var result = JUDGE.judge("{\"name\":\"艾琳\",\"open\":true}", OutputMode.JSON, ANY_OBJECT_WITH_FIELDS,
                json("[]"), references);
        assertThat(result.verdict()).isEqualTo("PASSED");
        assertThat(result.references()).extracting(References.Match::id, References.Match::similarity)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("with", 100),
                        org.assertj.core.groups.Tuple.tuple("without", 50));
        assertThat(References.text("门没锁，进来吧", "门没锁，请进来吧")).isBetween(60, 99);
        assertThat(References.text("abc", "xyz")).isZero();
        assertThat(JUDGE.judge("oops", OutputMode.JSON, ANY_OBJECT_WITH_FIELDS, json("[]"), references).references())
                .allMatch(match -> match.similarity() == 0);
    }

    private static final JsonNode ANY_OBJECT_WITH_FIELDS = json("""
            {"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object","required":[],
             "additionalProperties":false,"properties":{"name":{},"open":{}}}""");
}
