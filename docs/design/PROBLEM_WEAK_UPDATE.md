# 题目展示热更新

已发布题包提供不可变基线。V9 的 SQLite 展示覆盖表按题号、版本和语言覆盖文案，另存审计记录。修改后重新读取题目详情即可看到新文案。覆盖不会改变题包摘要、已有运行或草稿。

## 更新接口

配置展示管理令牌后，管理员可使用 `PUT /api/admin/problems/{problemId}/presentation`，可选查询参数为 `version` 和 `locale`。使用受控管理端发送请求，令牌不进入公开前端。成功响应返回 `presentationVersion`。这是展示覆盖专用接口。账号、设置、用户草稿、运行与题包发布各自使用独立接口。

| 类别 | 例子 | 是否可热更新 |
|---|---|---|
| 展示文字 | 标题、题面描述、中英文 i18n 文案、提示语 | 是 |
| 默认槽 | `defaultSlots`，即练习开始时预填的 system/user 内容 | 是 |
| 判题内容 | `caseIds`、`assertions`、公开用例输入、判题参数、`schema.json`、`messages` 结构、`requiredVariables` | 否，必须发新版本 |

题库页和课程页都读取详情中的可选 `i18n.hint`，按普通文本显示。课程讲解来自 lessons.ts。用例、规则、模板结构或词表变化需创建不可变新版本。课程 004–016 的 v2 已提供两组公开用例，题包支持文本及 JSON 模式。

[实施任务](../tasks/HOT-UPDATE.md) · [接口](API.md) · [评分](JUDGE.md)
