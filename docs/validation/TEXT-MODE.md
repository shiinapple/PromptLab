# 纯文本题后端验收

日期 2026-11-29。后端使用 Java 21、临时 SQLite 和本机 HTTP。验收覆盖题包加载、详情、结果提交与数据库状态。

| 命令 | 环境 | 退出码 | 结果 |
| --- | --- | --- | --- |
| `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./backend/mvnw -f backend/pom.xml -B -ntp test-compile` | 原工作区 | 0 | 编译阶段完成，未执行测试。 |
| `"$(/usr/libexec/java_home -v 21)/bin/jshell" --class-path "$(cat /tmp/promptlab-text-java-cp)" -` | 原工作区沙箱 | 1 | JShell 默认执行引擎无法绑定 loopback。 |
| `"$(/usr/libexec/java_home -v 21)/bin/jshell" --execution local --class-path "$(cat /tmp/promptlab-text-java-cp)" -` | 原工作区沙箱 | 0 | JShell 报 `NoClassDefFoundError`，未生成哈希。 |
| `"$(/usr/libexec/java_home -v 21)/bin/java" --class-path "$(cat /tmp/promptlab-text-java-cp)" /tmp/PromptLabTextHash.java` | 原工作区 | 0 | 临时入口调用现有 `ProblemCatalog.loadVersion("004", 1).contentHash()`，生成登记哈希。classpath 取自 Maven Surefire 报告。 |
| `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./backend/mvnw -f backend/pom.xml -B -ntp clean verify` | 原工作区沙箱 | 1 | 124 项，61 通过、0 断言失败、63 错误、0 跳过。日志记录 loopback 绑定被拒和 Mockito MockMaker 初始化失败。 |
| `diff -qr -x target -x .DS_Store backend "$trial/backend"` 和 `diff -qr -x .DS_Store content "$trial/content"` | 对照隔离副本 | 均为 0 | `trial=/tmp/promptlab-text-verify.62vQKQ`，运行前确认后端与题包一致。 |
| `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./backend/mvnw -f backend/pom.xml -B -ntp clean verify` | 允许 loopback 的隔离副本 | 0 | 124 项通过，0 失败、0 错误、0 跳过。 |
| `git diff --check` | 原工作区 | 0 | 检查通过。 |

题库 lint 验证三个题目的全部四个版本哈希和题包文件清单。004 v1 加载无需 Schema，测试确认加载器不会访问该文件，并拒绝非法 `outputMode` 和 fixture 的未知断言 ID。集成测试逐项比对 004 详情与题包断言，验证 JSON 详情仍带 `judge.schema`。004 的四条 fixture 均用来测试前端上报的结果保存。旧请求缺少 `judgement`，或新请求带非法检查和矛盾判定时，接口返回 422，数据库运行记录逐列比对一致。

未运行浏览器端到端测试、真实模型调用、Lab 或生产部署。现有 004 fixture 是 1 条通过、3 条失败，其中一条同时触发两个断言，与设计文档 5.4a 的样例数量描述有差异。题包原文保留，本次验证的是 fixture 的断言 ID 和后端保存契约。004 需随支持文本判题的前端一起部署，旧前端未提交 `judgement` 的完成请求会收到 422。
