# 合并线上版本（codex/m4）说明

- 判题以服务端为准，不再有浏览器判题；`run.judged_by` 恒为 `server`。
- 迁移编号：V9 `problem_presentation`、V10 `client_judgement` 与线上库一致，未改动；本分支原 V9/V10 顺延为 V11 `problem_content`、V12 `run_score_and_references`；V13 起留给后续（管理后台草稿），V50+ 部署、V60 邮件。
- 题库：001–016 与线上字节一致（保留题号与哈希）；原 004–008 重新编号为 017–021。
- 纯文本题使用顶层 `outputMode: "text"`（等同 `output.mode`），可不带 schema.json；新增词表规则 `sentenceCount`、`maxChars`、`containsAll`、`containsInOrder`、`linePrefixesInOrder`、`notContains`（带 `words`）、`uniqueLines`，见 JUDGE.md。
- 题目展示热更新：表 `problem_presentation`，`PUT /api/admin/problems/{id}/presentation`（Bearer 令牌 `PROMPTPRACTICE_ADMIN_TOKEN`）与命令行 `--problem-presentation`，现在读写数据库目录。
- 前端：采用服务端判题版本，新手课程（第 0–13 课，连接题 004–016）保留在“新手课程”面板。线上版的新布局与浏览器判题未带入。
