# HOT-UPDATE 验收记录

日期 2026-11-29。验证使用本机 Java 21.0.8、Flyway 与 JDBC 自带的 SQLite 3.54.1、临时 SQLite 文件和本机 HTTP。全量验证在隔离副本执行，之后通过 `diff -qr` 核对后端源码与题包和工作区一致。

## 验收结果

| 验收 | 结果 |
|---|---|
| 001 发布哈希、启动与实时判题 | 通过。更新前后数据库登记的哈希一致，001 随覆盖记录重启成功。对同一份完整模型正文连续判题，更新前后均为 `PASSED`，`checks` 相同。清单中三个已发布版本的题包字节校验通过。 |
| V8 升级 V9 | 通过。先启动到 Flyway V8，写入账号、设置、运行、快照与判题结果，再对同一个文件升级到 V9。`PRAGMA integrity_check` 返回 `ok`，`PRAGMA foreign_key_check` 返回零行，原设置与运行可读取。 |
| 接口开关、令牌与 CSRF | 通过。缺令牌和错令牌均为 401。正确令牌仍需有效账号会话和现有 CSRF，缺 CSRF 返回 403。环境变量缺失时返回 404，通过命令行设置 Spring 属性也无法开启。 |
| 白名单与长度 | 通过。判题字段、嵌套判题字段、非现有槽名、空槽映射、不可组装的模板、重复 JSON 键、非法语言以及 UTF-8 文本和请求体超限均返回 400。错误未回显输入标记。 |
| 读取与回退 | 通过。题目列表显示新标题，详情显示新标题、描述、提示语与默认槽。覆盖对另一语言隔离，多次局部更新保留未提供字段。删除覆盖行后详情回复与 jar 基线完全一致。 |
| 审计 | 通过。API 和 CLI 都记录时间、题号、题目版本、语言、操作者、字段名、来源和覆盖版本号。检查了 SQLite 审计行与应用日志，未发现运行时生成的测试令牌。 |
| CLI 与 API 一致 | 通过。同一 JSON 分别走 API 与 CLI，四项覆盖列完全一致。非法字段、槽名或语言退出 2，覆盖和审计行均未改变。 |
| 历史运行与草稿 | 通过。逐列比对已有运行和 Prompt 快照，更新前后完全相同。重启后原判题详情与已保存草稿仍可原样读取。 |
| 默认槽与草稿 | 通过。无头 Chrome 启动打包后端和现有 Vue 页面。已有账号保存草稿后执行覆盖，新账号进入 001 时预填新版默认槽，旧账号刷新后仍加载原草稿。 |

## 复现入口

管理请求使用 `PUT /api/admin/problems/{problemId}/presentation`，`locale` 查询参数省略时为 `zh-CN`，`version` 省略时选择当前发布版。请求必须为 JSON，并带有效会话、`X-Practice-CSRF` 及 `Authorization: Bearer <token>`。服务仅从进程环境变量 `PROMPTPRACTICE_ADMIN_TOKEN` 取令牌。成功返回 `presentationVersion`。下列 JSON 可用于 001 的任一入口。

```json
{
  "title": "001 示例标题",
  "description": "请使用 JSON 回答。",
  "i18n": { "hint": "留意题目要求的字段。" },
  "defaultSlots": { "system": "请用角色的口吻回答旅人的问题。" }
}
```

单次写入一个题目版本和一种语言。正文可只提供要更新的字段，提示语用 `i18n.hint`。默认槽一旦提供，键集合必须与题包一致，文本需能被现有消息组装器处理。每个文本字段最多 8 KiB UTF-8，整个 JSON 最多 52 KiB。现有 Vue 页面使用标题、描述与默认槽，提示语通过题目详情 API 提供。

命令行使用已经迁移到 V9 的 SQLite 文件和与该库发布记录匹配的 jar。成功退出 0，标准输出为 JSON 摘要。无效输入退出 2，数据库写入失败退出 1。

```sh
java -jar backend/target/prompt-practice-0.1.0-SNAPSHOT.jar \
  --problem-presentation "$database" 001 1 zh-CN "$json_file"
```

其中 `database` 和 `json_file` 分别是目标数据库和更新 JSON 的文件路径。恢复某个版本、语言的 jar 基线时，删除 `problem_presentation` 中对应主键的覆盖行即可，审计记录会保留。

## 实际命令与结果

| 命令 | 退出码 | 结果 |
|---|---:|---|
| `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./backend/mvnw -f backend/pom.xml -B -ntp -o validate` | 0 | Maven 和本地依赖缓存可用，未运行测试。 |
| `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./backend/mvnw -f backend/pom.xml -B -ntp -o -DskipTests package` | 1 → 0 | 首次有编译错误，修正 JDBC 包名和 Jackson 类型后打包成功，未运行测试。 |
| `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./backend/mvnw -f backend/pom.xml -B -ntp -o -Dtest=PresentationIntegrationTest test` | 1 | 两次均退出 1。首次测试编译失败，使用启动端口属性后重新编译成功。第二次执行 2 项，均报类加载错误，随后改用 clean。 |
| `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./backend/mvnw -f backend/pom.xml -B -ntp -o clean verify`（工作区沙箱） | 1 | 共执行 157 项，57 项报错。沙箱禁止集成测试监听 loopback，也限制部分测试运行环境。 |
| `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./backend/mvnw -f backend/pom.xml -B -ntp -o clean verify`（隔离副本，允许 loopback） | 0 | 157 项通过，0 失败、0 错误、0 跳过。包括 2 项 HOT-UPDATE 集成测试。可执行 jar 已打包。 |
| `npm --prefix frontend run build` | 0 | Vue 生产构建通过。Vite 报告既有配置导入缺少文件扩展名的提示。 |
| `JAVA_HOME=$(/usr/libexec/java_home -v 21) node docs/agent/hot-update-browser.mjs /private/tmp/promptlab-hot-update-run.PkcR7A/backend/target/prompt-practice-0.1.0-SNAPSHOT.jar` | 1 → 0 | 首次默认槽和草稿通过，CLI 摘要被验证脚本与 JVM 标准错误合并后无法解析。重跑用 Java 21 并单独读取标准输出，两组通过，CLI 更新后的下一次详情请求可读到新描述。 |
| `git diff --check` | 0 | 已纳入 diff 的文件无空白错误。 |

## 未验证

未在 Lab 或生产环境迁移数据库，未验证线上反代，也未调用真实模型。Chrome 测试使用本机打包构建与临时账号。i18n 提示语验证到详情 API，当前页面没有专门的提示语展示。
