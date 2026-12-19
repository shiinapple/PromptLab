# 统一练习与评分 · 2026-12-19

所有者确认按本次开发计划执行。浏览器负责每次练习的规则检查及计分，覆盖直连、粘贴、文件、批量。用户自带模型，不建设可信排名。旧题包不可变，新增规则使用新版本。账号删除确认后立即执行。生产变更、真实发信及付费模型联调单独授权。

## 接口约定

- 题目详情返回 outputMode、可选 schema、cases[].assertions。参考答案在提交后返回。
- COMPLETED 正文附 judgement 对象，包含 verdict、score（0–100 整数）和 checks。每条包含 id、status、path、code、expected、actual，可带 dimension。后端检查身份、CSRF、大小、字段、枚举、检查项与当前运行绑定的题包，原子写入 judged_by=client 与 rules_hash。重试需提交相同内容。失败、取消不带成绩。历史记录不重算。
- 格式、完整性、约束、正确性分别为 20、30、30、20。只对有检查项的维度归一化，组内按权重算通过率。解析或结构错误计零分。警告不计分。所有必需项通过才判通过。完整批次等权平均，执行未结束不生成总分。学习进度单独展示历史最佳。
- 管理后台的题包样例校验仅用于发布前检查。AI 点评每次手动确认，与规则成绩分开。
- DELETE /api/problems/{id}/draft 提交 version、revision。清除该账号与该题版本的正文，保留递增 revision 防止旧标签覆盖。GET 返回 draft 和 revision。进度增加 casesAttempted、lastAttemptAt。未完成全部用例时最佳平均分为 null。
