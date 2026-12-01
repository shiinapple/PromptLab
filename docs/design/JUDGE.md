# 严格 JSON 判题体系

三个完整样题及题库维护规范见 [PROBLEMS](PROBLEMS.md)。

## 5.1 统一判题契约

所有题目必须能以明确 JSON 契约判题。不要求 JSON 文本的缩进、字段顺序、Unicode 转义写法相同，但必须整段是一个合法 JSON 值（每道样题根类型为 object）。允许标准 JSON 首尾空白；拒绝 Markdown 围栏、解释前缀/后缀、多段 JSON、尾随逗号、注释、非标准数值和重复对象键。不要用正则从一段回答中提取第一个 `{...}`，不要自动 trim 掉非 JSON 内容或修复语法。先由适配器提取最终 assistant 正文，不把上游响应外壳本身当作答案。浏览器只在正常结束后提交正文判题。手动粘贴由用户声明正文完整，记录 D0 来源。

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

解析建议：Jackson 启用重复键检测与 trailing tokens 检查，关闭 lenient JSON 选项，配置输入长度、嵌套深度、字符串与数值长度上限。JSON Schema 固定一个明确 draft（推荐 2020-12，库版本须验证）；只加载本地受信题目资源，不允许 validator 远程获取 `$ref`。Schema 管结构、类型、必填、枚举、数值范围；业务断言管与具体样例对应的答案。根对象附加字段是否允许由每题明确配置。不要默认类型强制转换：字符串 `"true"` 不等于布尔 `true`，金额字符串和数字按题目声明区分。

断言 DSL 只支持明确枚举的操作，例如 `equals`、`exists`、`nonBlank`、`arraySize`、`setEquals`、`uniqueBy`、`each`、`range`、`mapEquals`（使用受限 JSON Pointer，数组规则在 Java 中实现），不允许用户或远程题库执行任意 JavaScript/Python/SpEL/SQL。数值比较用 BigDecimal，字符串默认精确（如要 trim/大小写不敏感必须题目显式声明）；数组排序是否敏感由题目规定。规则由题目版本固定，业务规则不能由前端参数覆盖。首版不需要复杂的 JSONPath 脚本表达式；成熟库处理格式，少量自研白名单业务规则。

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

模型波动：同一 Prompt 和输入可能因模型版本、采样、网关路由、上下文或推理差异得到不同结果。平台只判定本次运行，记录客户端报告或用户声明的模型 ID、题目版本、用例、参数和来源；没有跨模型统一准确率承诺。若网关支持，可将 temperature 设置为较低且公开的默认值，但不能保证确定性，也不能在模型不支持时暗中替换；题库不依赖模型专有约束生成。默认公开样例，不做隐藏测试，不把多次通过合成 Prompt 泛化认证。一次运行处理一个公开用例。多个用例分别执行，明确每次调用可能消耗用户额度。

## 正式扩展边界

M1 先固定样题 002 所需的数组长度覆盖、键唯一和预期映射比较，在同一 JudgeService 顺序执行解析、Schema 和断言。M1 实际采用 POC-05 验证过的本地 2020-12 封闭子集，其整数语义、解析限额和离线引用均在该子集内验证；通用 Schema 库的候选评估后置，仅在扩展词汇范围时进行。清单中其余操作按实际用例逐一增加，受信题库发布时检查未知操作和期望值。原文和规则快照是输入，判题函数只返回 verdict 与有界反馈；原文保存、权限、并发和重试由 practice 管理。[数据模型](DATA_MODEL.md)

## 判题 v2（规划 P3）

**输出模式**（`problem.json` 可选 `"output": {"mode": ...}`，缺省 `json`）

| 模式 | 解析 | 说明 |
|---|---|---|
| `json` | 严格单个 JSON 值 | 现有行为，拒绝代码围栏和说明文字 |
| `json-lenient` | 允许整段正文被一个 Markdown 代码块包裹 | 去掉围栏后严格解析，并加一条 `WARN` 检查 `FENCE_STRIPPED` 提醒；只用于入门题 |
| `text` | 不解析 | 正文作为字符串判题；根 Schema 必须是 `type: string` |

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

`normalize` 可选 `trim`、`lowercase`、`collapseWhitespace`，两侧同时处理。数值按值比较（`68.5` 等于 `68.50`）。正则由题库作者提供，属于受信内容；匹配按字符读取次数设上限，防止灾难性回溯。

**得分**：每条断言可设正数 `weight`（缺省 1）。`score` = 通过权重 / 总权重 × 100，四舍五入；格式错误为 0；没有断言且结构通过为 100。得分只是练习反馈，判定仍以全部断言通过为准。

**参考答案（开放题）**：用例可带 `references: [{id, label: {zh-CN, en}, output}]`，一题可以给多个变体（例如“包含某信息”和“不包含某信息”）。判题后对每个参考答案给出相似度：JSON 模式按叶子字段（JSON Pointer 与值）的交并比计算，文本模式按字符二元组的 Dice 系数计算（中英文都适用）。相似度**只供参考，不影响判定**。问题 API 只返回参考答案的名称，参考答案正文随已判题的运行返回，供用户在页面上对照。
