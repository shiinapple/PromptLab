# 题目热更新任务卡（发给 Codex）

状态：DONE（2026-11-29，本地验收通过）

[验收记录](../validation/HOT-UPDATE.md)

依据：[题目热更新接口（草案）](../design/PROBLEM_WEAK_UPDATE.md)。范围与契约以该文档为准，本卡只定义实施边界与验收。

## 目标

让展示文字和默认槽可以不经构建、不经部署，直接生效；判题内容的改动仍然走新版本流程。提供两个入口：配置令牌保护的管理接口，以及直接写 SQLite 覆盖表的命令行工具。两者使用同一套白名单校验。

## 范围（做）

1. **覆盖表迁移**：新增 Flyway 迁移 `V9__problem_presentation.sql`（当前最新为 V8）。表按题号、版本、语言保存覆盖字段：标题、描述、i18n 文案、`defaultSlots`，并记录更新时间与操作者。
2. **读取合并**：`ProblemCatalog` 读取题目时，先取 jar 内容作为基线，再叠加覆盖表中的展示字段。判题路径只读 jar 内容，不读覆盖表。
3. **管理接口**：`PUT /api/admin/problems/{problemId}/presentation`。
   - 鉴权：令牌只从环境变量 `PROMPTPRACTICE_ADMIN_TOKEN` 读取（Spring 绑定为 `promptpractice.admin.token`）。不写入配置文件、不进仓库、不进日志。缺少或错误的令牌返回 401，未设置环境变量时接口整体关闭。
   - CSRF：沿用现有机制。
   - 请求体只接受白名单字段；其它字段返回 400，错误信息不回显内容。
   - 成功后返回覆盖版本号。
   - 写入审计：记录时间、题号、字段名、操作来源，不记录令牌。
4. **命令行工具**：直接写 SQLite 覆盖表，复用同一份白名单与校验代码，不另写一套规则。输入为 JSON 文件，输出为变更摘要。
5. **测试**，见下文。

## 范围（不做）

- 不改判题内容：`caseIds`、`assertions`、公开用例输入、判题参数、`schema.json`、`messages` 结构、`requiredVariables` 都不进入白名单。
- 不改 `content/problems/hashes.json` 的计算方式，不重新生成已发布版本的哈希。
- 不改判题器、Schema 子集或 `outputMode` 相关断言（它们属于 [LESSON_PROBLEMS](../design/LESSON_PROBLEMS.md) 的另一批工作）。
- 不做热加载文件目录，不做外部存储。
- 不引入新的中间件、队列或缓存服务。
- 前端不做管理界面，本次只提供接口和命令行工具。

## 白名单

| 字段 | 允许 | 说明 |
|---|---|---|
| `title`、`description` | 是 | 按语言分别保存，语言只允许 `zh-CN`、`en` |
| `i18n.*` 中的展示文案 | 是 | 不含判题参数 |
| `defaultSlots.*` | 是 | 只替换文本，不得新增或删除槽名；槽名必须与题目 `slots` 一致 |
| 其它任何字段 | 否 | 返回 400 |

长度上限与现有输入上限保持一致。

## 验收标准

- **回归（必须）**：对 001 做一次展示字段热更新后，题目哈希不变，服务正常启动，判题结果与更新前一致。这条覆盖 [2026-11-29 部署事故](../personal/reports/milestones/2026-11-29-lab-deploy-f9be2fa.md) 的场景。
- 迁移：V8 → V9 在已有 SQLite 数据上可以执行，`integrity_check` 与 `foreign_key_check` 通过。
- 接口：
  - 无令牌 401，错令牌 401，未配置令牌时接口不可用。
  - 白名单外字段 400；超长内容 400。
  - 覆盖后读取题目返回新文本；删除覆盖记录后回到 jar 基线。
  - 审计记录存在且不含令牌。
- 命令行工具：与接口对同一输入得到相同结果；非法输入不写库。
- 判题：覆盖表内容改变后，已保存的运行与判题结果不变。
- 默认槽：改动后，新练习开始时预填新内容；已保存的草稿不被覆盖。
- 运行 `mvnw verify`，记录命令、退出码和测试数量。

## 验证与交付

- 证据写入 `docs/validation/HOT-UPDATE.md`，记录真实命令、退出码、测试数量、失败与未验证项。
- 状态同步到 `docs/tasks/README.md`；本卡状态在完成后改为 DONE。
- 交付报告保存到 `docs/personal/reports/milestones/`，文件名 `YYYY-MM-DD-hot-update.md`，并在最终回复附链接。
- 不提交、不推送，除非所有者明确要求。
- 不把真实令牌、Key 或服务器地址写进仓库、报告或测试 fixture。

## 工作约束

- 一次只做本卡，不顺带改其它题目或其它模块。
- 发现 [LESSON_PROBLEMS](../design/LESSON_PROBLEMS.md) 或 [PROBLEM_WEAK_UPDATE](../design/PROBLEM_WEAK_UPDATE.md) 与代码不符时，先记到 `docs/issues/`，不要擅自改契约。
- 文档与代码冲突时以所有者确认的文档为准，并指出差异。
- 不删除测试，不降低断言。
