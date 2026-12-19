# 课程题包后端白名单（发给 Codex）

课程白名单现已覆盖 004–016。当前版本见[统一练习](UNIFIED-PRACTICE.md)。以下保留 2026-11-29 的原始需求。

依据：[课程题目规格](../design/LESSON_PROBLEMS.md) 第一批（第 2、5、7、11 课）· [判题规则](../design/JUDGE.md) · [题包契约](../design/PROBLEMS.md#正式题目包与版本契约)。

## 背景

前端判题已实现 `containsInOrder`、`notContains`、`uniqueLines`（[judge.ts](../../frontend/src/judge/judge.ts)）。题包 `content/problems/005`–`008` 已写入，并登记在 `releases.json` 与 `hashes.json`。后端 `ProblemCatalog` 的文本断言白名单还只有 `sentenceCount`、`maxChars`、`containsAll`，因此加载时会拒绝这四个题包。

`mvn -Dtest='ProblemCatalog*Test' test` 当前失败：`ProblemCatalogLintTest` 报 `005/v1/cases/case-1.json Invalid case assertion ID or operation`。

## 范围（做）

1. `backend/src/main/java/cn/shiinapple/promptpractice/problem/ProblemCatalog.java`：把 `TEXT_ASSERTIONS` 扩展为 `sentenceCount`、`maxChars`、`containsAll`、`containsInOrder`、`notContains`、`uniqueLines`。不要改动其他校验逻辑。
2. 测试：`ProblemCatalogLintTest` 通过；如有必要，为新增三种操作补 lint 边界测试。

## 范围（不做）

- 不改题包内容（`content/problems/00[5-8]/`）与 `hashes.json`、`releases.json`。若 lint 报哈希不一致，先报告，不要擅自改哈希。
- 不改前端、不改 `schema.json` 子集、不新增断言操作以外的能力。
- 不提交、不推送，除非所有者明确要求。

## 验收

- `mvn -B -ntp test` 退出 0，记录测试数量与命令。
- 结果写入 `docs/validation/LESSON-PACKS-BE.md`，并同步 `docs/tasks/README.md` 状态。
