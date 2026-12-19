# 浏览器判题与统一评分

三个完整样题及题库维护规范见 [PROBLEMS](PROBLEMS.md)。

## 5.1 统一判题契约

直连、粘贴、文件导入和批量练习都调用浏览器 Worker 中的 grade。运行时使用冻结版本、用例和原始正文。Java 校验提交者、大小、检查项 ID、状态和结果结构，保存客户端判定。旧记录保持原判题来源。成绩仅供个人练习，不提供防作弊和排名。详见[接口约定](../tasks/UNIFIED-PRACTICE.md)。

| 维度 | 权重 | 示例 |
|---|---:|---|
| 格式 | 20 | JSON 解析、Schema、标题顺序 |
| 完整性 | 30 | 必需字段数量、逐项覆盖、负责人 |
| 约束 | 30 | 字数、用词、唯一性 |
| 正确性 | 20 | 枚举值、映射、退款结论、逐字引文 |

单题按适用维度计算。先用每个维度内通过的检查项权重之和除以该维度的总权重，再乘维度权重。将各维度结果相加，除以适用维度权重之和，乘 100 后四舍五入。每项默认权重 1，WARN 不参与。JSON 解析或 Schema 失败直接得 0 分。其余失败最高 99 分。必需项全过才得 100 分。

例如只有完整性和约束两组，完整性全部通过，约束两项等权且通过一项，得分为 (30 + 15) ÷ 60 × 100 = 75。批次须每个用例均有成绩才显示算术平均分，过关看每个用例的判定。进度页单独统计各用例历史最佳。

### 严格 JSON 流程

严格 JSON 题按以下契约判题。不要求 JSON 文本的缩进、字段顺序、Unicode 转义写法相同，但必须整段是一个合法 JSON 值（每道样题根类型为 object）。允许标准 JSON 首尾空白；拒绝 Markdown 围栏、解释前缀/后缀、多段 JSON、尾随逗号、注释、非标准数值和重复对象键。不要用正则从一段回答中提取第一个 `{...}`，不要自动 trim 掉非 JSON 内容或修复语法。先由适配器提取最终 assistant 正文，不把上游响应外壳本身当作答案。浏览器只在正常结束后执行判题。手动粘贴由用户声明正文完整，记录 D0 来源。

```mermaid
flowchart TD
  A[完整 assistant 正文] --> B{严格解析单个JSON值}
  B -- 失败 --> C[FORMAT_ERROR / 原文与解析位置]
  B -- 成功 --> D{Schema结构校验}
  D -- 失败 --> E[FORMAT_ERROR / 字段路径和约束]
  D -- 成功 --> F{确定性业务断言}
  F -- 失败 --> G[WRONG_ANSWER / 预期与实际]
  F -- 成功 --> H[PASSED]
  D -. 非计分参考信息 .-> I[展示但不影响结果]
```

浏览器使用本地解析器和封闭的 Schema 子集，限制输入长度和嵌套深度。Schema 管结构、类型、必填项、枚举和数值范围。业务断言检查与具体用例对应的答案。

题包只使用白名单操作，禁止动态执行脚本或加载外部资源。用户可以查看当前用例的检查规则。

反馈结构示例：

```json
{
  "status": "COMPLETED",
  "verdict": "WRONG_ANSWER",
  "checks": [
    {"id": "json", "status": "PASS"},
    {"id": "schema", "status": "PASS"},
    {"id": "boundary-5", "path": "/cases", "status": "FAIL",
     "expected": {"length": 5, "expectedValid": false},
     "actual": {"length": 5, "expectedValid": true}}
  ]
}
```

规则失败要显示可操作的具体信息；通过的字段可以收起，未通过规则展开。显示完整模型原始回复并提供复制，格式化视图仅对解析成功正文作为额外展示，不代替原文。任何 `referenceOnly` 字段均不阻止通过，必须明确标为未自动评价。

模型波动：同一 Prompt 和输入可能因模型版本、采样、网关路由、上下文或推理差异得到不同结果。平台只判定本次运行，记录客户端报告或用户声明的模型 ID、题目版本、用例、参数和来源；没有跨模型统一准确率承诺。若网关支持，可将 temperature 设置为较低且公开的默认值，但不能保证确定性，也不能在模型不支持时暗中替换；题库不依赖模型专有约束生成。默认公开样例，不做隐藏测试，不把多次通过合成 Prompt 泛化认证。一次测试处理题目的全部公开用例（与 LeetCode 一致）：直连模式按用例顺序串行调用，每个用例各调用一次，明确告知用例数并可能消耗相应额度；全部用例判定后再给出汇总。任一用例失败不提前停止，只有用户主动停止或保存失败时中断剩余用例。

## 正式扩展边界

Java JudgeService 用于发布前校验题包样例。浏览器对已登记的各版本样例执行回归，比较判定与失败项。保存、权限、并发和幂等由服务端负责。

## 判题模式

**输出模式**（`problem.json` 可选 `"output": {"mode": ...}`，缺省 `json`）

| 模式 | 解析 | 说明 |
|---|---|---|
| `json` | 严格单个 JSON 值 | 现有行为，拒绝代码围栏和说明文字 |
| `json-lenient` | 允许整段正文被一个 Markdown 代码块包裹 | 去掉围栏后严格解析，并加一条 `WARN` 检查 `FENCE_STRIPPED` 提醒；只用于入门题 |
| `text` | 不解析 | 正文作为字符串判题；无需 Schema |

**Schema 子集补充**：`number`；标量与字符串的 `enum`；字符串 `minLength` / `maxLength`（按 Unicode 码点）和任意 `pattern`（`\\S` 仍报 `BLANK`）；数组 `minItems` / `maxItems`。

**断言白名单**（`path` 为 JSON Pointer，`text` 模式下用 `""` 指整段正文）

| op | 字段 | 失败码 |
|---|---|---|
| `equals` | `expected`，可选 `normalize` | `NOT_EQUAL` |
| `oneOf` | `expected[]` | `NOT_ONE_OF` |
| `setEquals` | `expected[]`，可选 `key`；不计顺序、计重复 | `SET_MISMATCH` |
| `contains` / `notContains` | `expected`（字符串或字符串数组） | `MISSING_TEXT` / `FORBIDDEN_TEXT` |
| `matches` | `pattern`，整段匹配 | `PATTERN`，超出步数上限为 `PATTERN_LIMIT` |
| `length` | `unit`（chars / words / lines / items），`min` / `max` | `LENGTH` |
| `numberRange` | `min` / `max`（BigDecimal） | `RANGE` |
| `each` | `rule`：对数组每项执行一条子规则 | 子规则的失败码，路径指到具体项 |
| `arraySize` / `uniqueBy` / `mapEquals` | 同前；`uniqueBy`、`mapEquals` 现支持任意标量键和任意值 | 同前 |

`normalize` 可选 `trim`、`lowercase`、`collapseWhitespace`，两侧同时处理。数值按值比较（`68.5` 等于 `68.50`）。正则由题库作者提供，属于受信内容；浏览器判题线程超时后终止，不提交未完成的成绩。

**得分**按本文开头的四维公式计算。

**参考答案（开放题）**：用例可带 `references: [{id, label: {zh-CN, en}, output}]`，一题可以给多个变体（例如“包含某信息”和“不包含某信息”）。判题后对每个参考答案给出相似度：JSON 模式按叶子字段（JSON Pointer 与值）的交并比计算，文本模式按字符二元组的 Dice 系数计算（中英文都适用）。相似度**只供参考，不影响判定**。问题 API 只返回参考答案的名称，参考答案正文随已判题的运行返回，供用户在页面上对照。
## 纯文本题型扩展

**题目声明**：题目版本新增可选字段 `outputMode`，取值 `json`（缺省，现有行为）或 `text`。`text` 题不做 JSON 解析，不要求 Schema；原始正文按原样保存、展示和判题。

**新增断言（只在 `text` 题使用，操作固定，不支持脚本）**

| 操作 | 参数 | 含义 |
|---|---|---|
| `sentenceCount` | `equals: N` | 按 `。！？!?` 与换行切分，去掉空段后段数等于 N |
| `maxChars` | `max: N` | 去掉所有空白字符后，Unicode 码点数不超过 N（与前端字数显示一致） |
| `containsAll` | `words: [...]`，可选 `caseInsensitive: true` | 每个词都以子串形式出现；默认区分大小写 |
| `containsInOrder` | `words: [...]`，可选 `caseInsensitive: true` | 按词表顺序匹配子串，从上一个匹配结束的位置继续查找 |
| `linePrefixesInOrder` | `words: [...]`，可选 `caseInsensitive: true` | 按换行符切分并去掉行首空白，依次匹配各词作为行首前缀；每次匹配须在前一次之后的行，允许跳过中间行 |
| `notContains` | `words: [...]`，可选 `caseInsensitive: true` | 任一禁用词以子串形式出现即失败 |
| `uniqueLines` | 无 | 按换行符切分，去掉每行首尾空白并忽略空行；至少有一条非空行，且非空行不得重复，区分大小写 |

- 支持 `caseInsensitive` 的操作默认区分大小写。`containsInOrder` 和 `linePrefixesInOrder` 失败时返回 `MISSING_WORD`，`notContains` 失败时返回 `FORBIDDEN_WORD`，`uniqueLines` 对没有非空行和有重复行分别返回 `EMPTY` 和 `DUPLICATE_LINE`。
- 空白输出由提交接口拒绝；单独执行前端判题时，各操作仍按表中规则处理。例如空文本未包含禁用词时，`notContains` 检查通过。
- 断言规则由题目版本固定，前端不能覆盖。
- 前端返回的 `checks` 条目包含 `id`、`path`、`status`、`code`、`expected`、`actual`。文本断言的 `path` 为空字符串，`id` 取所选用例的断言 ID，例如题目 005 的 `heading-order`；`op` 供前端选择操作。后端校验检查项的结构、ID 归属及 verdict 一致性。
- 课程 v2 增加 answer、owners、quoteFrom、checklist、audience 和 allowedWords，分别检查最终标签、逐行负责人、引文、自检格式、分段术语和词表。实际内容是否合理仍需学员复核。
- AI 点评需要用户逐次确认发送内容，调用用户自己的模型。点评不计分，不写入练习历史。

[全版本样例测试](../../frontend/test/unified.test.mjs)覆盖发布清单对应版本的正反例、失败 ID 与评分边界。
