# FRONTEND-JUDGE 后端验收

日期 2026-11-29。后端使用本机 Java 21、临时 SQLite 文件和本机 HTTP。允许 loopback 的隔离副本只复制了 `backend/` 和 `content/`，排除了构建目录。运行前通过 `diff -qr` 确认源码、测试和题包与工作区一致。

## 验证结果

| 场景 | 实际结果 |
|---|---|
| 规则下发 | 001 和 002 的题目详情下发 `judge.schema` 和数组形式的 `cases[].assertions`，与对应题包 JSON 内容一致。002 当前版本、显式旧版本和中英文请求均有覆盖。保留 `grading`，详情无 fixture。 |
| 客户端结果 | 三种合法 verdict 均可保存。缺少 `judgement`、非法 verdict 和状态、65 项 checks、未知 ID、多余字段、非法结构及 verdict 矛盾均返回 422 `INVALID_RESULT`。每次拒绝后，运行行所有列与提交前一致。 |
| 原文和幂等 | 达到 256 KiB 上限的 UTF-8 原文完整返回，包含首尾空白、汉字和非 JSON 正文，超限仍返回 413。重复提交相同结果可重放，JSON 对象属性换序不影响幂等。变更判定结果返回 409。 |
| 判定来源与版本 | 完成结果及详情返回 `judgedBy=client`。数据库保存的 `rules_hash` 等于 `hashes.json` 中运行绑定版本的登记值，发布版变化后仍取旧版本的值。 |
| V9 升 V10 | 先建立带已完成运行的 V8 库，再逐次升到 V9 和 V10。V10 的旧运行返回 `judgedBy=server`，`rules_hash` 为空，原有各列和快照逐列一致。`PRAGMA integrity_check` 返回 `ok`，`PRAGMA foreign_key_check` 返回零行。 |
| 判题用例 | 现有 TypeScript 判题测试覆盖 001 v1、002 v1 和 002 v2 的全部用例 fixture，并核对 verdict 与失败断言 ID。后端继续运行题包哈希、文件清单和规则格式检查。 |

## 实际命令与结果

| 命令 | 环境 | 退出码 | 结果 |
|---|---|---:|---|
| `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./backend/mvnw -f backend/pom.xml -B -ntp clean verify` | 工作区沙箱，首次 | 1 | 编译阶段发现 Java 泛型推断问题，0 项测试，随后修正。 |
| `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./backend/mvnw -f backend/pom.xml -B -ntp clean verify` | 工作区沙箱，第二次 | 1 | 执行 113 项，0 失败、59 错误、0 跳过。沙箱禁止监听本机端口，Mockito 的 Byte Buddy 自附加也失败。 |
| `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./backend/mvnw -f backend/pom.xml -B -ntp clean verify` | 允许 loopback 的隔离副本，首次 | 0 | 113 项通过，0 失败、0 错误、0 跳过。 |
| `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./backend/mvnw -f backend/pom.xml -B -ntp clean verify` | 允许 loopback 的隔离副本，最终 | 0 | 114 项通过，0 失败、0 错误、0 跳过。包含新增的旧版本哈希测试。 |
| `node --experimental-strip-types --test frontend/test/judge.test.mjs` | 工作区，Node.js v26.13.1 | 0 | 13 项通过，0 失败、0 跳过。 |
| `diff -qr -x target backend /private/tmp/promptlab-frontend-judge.xvBFkj/backend` 和 `diff -qr content /private/tmp/promptlab-frontend-judge.xvBFkj/content` | 对照最终隔离副本 | 均为 0 | 内容一致。 |
| `git diff --check HEAD` | 工作区 | 0 | 无空白错误。 |

## 未验证

前端页面接入新契约后的浏览器端到端流程、Lab 和生产部署及真实模型调用尚未验证。旧前端提交 `COMPLETED` 时缺少 `judgement` 会收到 422。等前端接入后再协同部署到 Lab 或生产。
