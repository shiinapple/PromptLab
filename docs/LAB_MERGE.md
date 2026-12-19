# 合并线上版本（codex/m4）说明

> 2026-12-01 合并记录。以下判题位置为当时版本，2026-12-19 开发版以[统一练习与评分](tasks/UNIFIED-PRACTICE.md)为准。

- 判题以服务端为准，不再有浏览器判题；`run.judged_by` 恒为 `server`。
- 迁移编号：V9 `problem_presentation`、V10 `client_judgement` 与线上库一致，未改动；本分支原 V9/V10 顺延为 V11 `problem_content`、V12 `run_score_and_references`；V60 邮件；之后的迁移从 V61 起（V60 执行后 Flyway 不接受更小的版本号），管理后台草稿为 V61。
- 题库：001–016 与线上字节一致（保留题号与哈希）；原 004–008 重新编号为 017–021。
- 纯文本题使用顶层 `outputMode: "text"`（等同 `output.mode`），可不带 schema.json；新增词表规则 `sentenceCount`、`maxChars`、`containsAll`、`containsInOrder`、`linePrefixesInOrder`、`notContains`（带 `words`）、`uniqueLines`，见 JUDGE.md。
- 题目展示热更新：表 `problem_presentation`，`PUT /api/admin/problems/{id}/presentation`（Bearer 令牌 `PROMPTPRACTICE_ADMIN_TOKEN`）与命令行 `--problem-presentation`，现在读写数据库目录。
- 前端：采用服务端判题版本，新手课程（第 0–13 课，连接题 004–016）保留在“新手课程”面板。线上版的新布局与浏览器判题未带入。
- 文档中“前端判题”的描述（JUDGE、ARCHITECTURE、PROBLEMS）已作废，以 DECISIONS 的 2026-12-01 一行为准。
- 2026-12-01 起前端换回线上的黑橙（仿 LeetCode）界面：新手教程与题库两个区、侧边目录、首页（第 0 课与题库列表）不能做题、左右与上下可拖动分栏、模型设置为弹窗；样式在 `frontend/src/styles/lab.css`，其中“令牌映射”让旧的 `--color-*` 令牌跟随这套配色。判题仍以服务端为准。
- 引导（2026-12-01）：登录后首次进入（未配置模型）或注册后弹出分步引导窗口：选“配置模型直连”（常用服务预设，填 Base URL 与 Key 后自动获取模型列表）或“手动运行”（终端命令）。手动运行在测试区为每个用例建一条运行，复制命令到终端，把终端打印的全部 JSON 粘贴回来后由服务端逐个判题。
