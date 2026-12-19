# 前端判题任务卡（发给 Codex）

> 此处记录 11 月版本。现行契约要求提交 score，详见[统一练习与评分](UNIFIED-PRACTICE.md)。

状态：DONE（2026-11-29，后端验收通过，见[验证记录](../validation/FRONTEND-JUDGE.md)）

依据：[接口契约](../design/API.md#前端判题契约待实现) · [判题规则](../design/JUDGE.md)（5.1 已标注改动） · [决策记录](../DECISIONS.md) 决策变更记录中“判题位置”一行。

## 目标

所有题目的判题移到浏览器。Java 后端删除服务端判题，改为下发规则、校验并保存前端提交的判定结果。

## 前置条件

- HOT-UPDATE 已按所有者指定范围单独提交（`3892dd3`）。
- 前端判题引擎由 Claude 在 `frontend/` 实现。Codex 不改 `frontend/`。

## 范围（做）

1. **规则下发**：`GET /api/problems/{problemId}` 返回 `judge.schema` 和每个 `cases[].assertions`，按契约实现。
2. **结果提交**：`POST /api/runs/{runId}/result` 接受 `judgement`，按契约校验后保存。
3. **迁移 V10**：`runs` 增加 `judged_by`（默认 `'server'`，`CHECK` 为 `'server'` 或 `'client'`）与 `rules_hash`（可空）。已有运行不改写。
4. **删除服务端判题**：`PracticeRuns` 不再调用 `JudgeService`；删除 `judge` 包及其专用测试。`ProblemCatalog` 保留加载规则的能力。
5. **测试**：
   - 规则下发：`judge.schema` 与断言内容与题包文件一致。
   - 结果提交：合法 `judgement` 写入成功；非法枚举、超量 `checks`、未知 id、`verdict` 与 `checks` 矛盾，均返回 422 且不写库。
   - 迁移：V9 库升级 V10 后，旧运行 `judged_by = 'server'`，`integrity_check` 与 `foreign_key_check` 通过。
   - 原文仍然完整保存。

## 范围（不做）

- 不改题包内容、`hashes.json` 与已发布版本。
- 不改 `schema.json` 子集和断言操作集合。
- 不做服务端复判或抽查。

## 验收

- `./backend/mvnw clean verify` 退出 0，记录测试数量与命令。
- 记录验证证据到 `docs/validation/FRONTEND-JUDGE.md`，并在 `docs/tasks/README.md` 同步状态。
- 不提交、不推送，除非所有者明确要求。
- 不删除测试，不降低断言。
