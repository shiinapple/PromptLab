# 测试与发布验收

PoC 的状态按实测环境记录。每项的命令、退出码和证据见表中链接。开发任务的进度与验收在[任务卡](tasks/README.md)。

## 统一练习版本 · 2026-12-19

Java 21.0.8、Node 26.13.1、macOS。后端离线 clean verify 通过 225 项，前端通过 138 项，均无跳过。类型检查和 Vite 生产构建通过。20 个题号共 34 个版本，55 个版本用例中的 187 条样例参与回归。浏览器练习 16 组、账号与后台 4 组、双语与可用性 6 组通过。新增 13 个版本，原有 21 个版本的登记摘要未变。

| 路径 | 本地证据 | 仍需核验 |
|---|---|---|
| Chrome + 模拟网关 | 列表、普通响应、SSE、取消与断流、目标切换、保存重试、AI 点评逐次确认、批量失败恢复 | 生产 HTTPS、真实跨域预检与计费停止 |
| Chrome + 本地 Java / SQLite | 注册空正文 201、引导、草稿冲突、历史对比、退出重登、复练、注销、后台发布 | 线上版本及真实邮箱 |
| Bash 和 zsh + Python 3 | 本机模拟 HTTP，成功项保留、失败返回码、临时文件清理 | 真实服务和 Windows 终端 |
| Safari、Firefox、其他网关 | 本次未验证 | 逐个记录浏览器、版本、网关、连接方式和结果 |
| 备份、巡检与发布 | 真实 SQLite 备份与恢复测试、模拟巡检告警及部署回滚脚本 | 真实 systemd、Nginx、磁盘权限、备份清理和 webhook 送达 |

重跑时在 backend 运行 `./mvnw -o -B -ntp clean verify`（本机缓存已备齐）。在 frontend 运行 `npm run typecheck`、`npm test`、`npm run build`、`npm run test:e2e`、`npm run test:accounts` 和 `npm run test:m5`。单独检查注册可运行 `npm run test:accounts -- --onboarding`。仓库根目录下用 `bash deploy/monitor/test-check.sh` 和 `bash deploy/release/test-release.sh` 做隔离演练。所有这些测试均不需要真实模型密钥。

## 验证门槛

POC-04 为 M0 提供了 Java 与 SQLite 基线。更换核心依赖时，用临时库复验启动、重启、升级与失败回滚。M1 和 M2 的判题、D0 与直连已有本机验收。上线前在 M6/M7 复验目标 HTTPS、浏览器、主机负载和备份恢复。

## PoC 后续安排

| PoC | 已有证据 | 剩余工作与时机 |
|---|---|---|
| [01](validation/POC-01.md) | 独立 Mock 34/34；M2 正式 SPA 本机 Mock PASS | M6 取得授权后，用选定真实 HTTPS Origin、浏览器和网关验证预检、普通/SSE 和取消。上游计费终止单列，未通过的组合走 D0 并明确支持范围。 |
| [02](validation/POC-02.md) | 独立 Mock 11/11；M2 正式 SPA 凭据与候选 CSP 本机 PASS | M4 接入真实账号会话。M6 在目标 Nginx 与 HTTPS 浏览器组合验证 CSP、跨标签会话行为与可用网关。 |
| [03](validation/POC-03.md) | 主实验 108/108 已结项；T3 仅本次端点观察 | 保留历史，出现新教学目标或明确的模型差异问题时才扩展。 |
| [04](validation/POC-04.md) | 本机及受限 Linux 容器各 10/10 | M0 用正式工程复核连接与迁移；M6/M7 用代表性并发、真实规模数据、主机磁盘和部署共存环境测长负载、恢复、异常重启。 |
| [05](validation/POC-05.md) | 样题 002 本机 PASS，M6 16 线程共 640 次边界判题通过 | [M6-03](validation/M6-03.md)已完成目标机 HTTP 并发和长时 Mock 负载。 |
| [06](validation/POC-06.md) | M2 四来源一致性、本轮 macOS 与 Debian Bash Mock 各 8/8 | Windows PowerShell 和本轮真实网关未验证。 |
| [07](validation/POC-07.md) | NOT_RUN，独立后置 | 003 准备发布时用一张受信虚构题图和一个授权视觉端点，对 MIME、大小、快照、直连与 D0 验证。 |

## 目标环境复验

2026-11-28 的追加证据见 [M6-02 响应头与 Mock SSE](validation/M6-02.md)、[M6-04 本机安全复验](validation/M6-04.md)、[M6-05 本机恢复回滚](validation/M6-05.md) 和 [M6-06 macOS/Linux D0](validation/POC-06.md#2026-11-28-m6-06-跨平台复核)。lab HTML 缺 CSP 和 Referrer-Policy，见[问题 016](issues/016-lab-spa-missing-csp.md)。

| 验证范围（见上表安排） | 操作与通过标准 |
|---|---|
| 网关和浏览器 | 从真实 HTTPS Origin 验证 CC Switch、Magpie、Ollama、至少一个目标用户常用公网兼容网关和一个官方 Chat Completions API。覆盖目标 macOS/Windows/Linux 与 Chromium/Safari/Firefox 的代表组合。记录版本、协议、Origin 白名单能力、预检、权限提示、列表、普通生成、SSE 和取消。浏览器与 CLI 分别记录通过或失败原因，暂未测试标未验证 |
| 凭据与 CSP | 验证公网 HTTPS、受限 loopback、同源业务 API 与脚本策略；核对配置切换、重定向拒绝、清除和注销。抓取请求和日志确认未发 Key 给平台；核对不可信链接、图片及文本不执行、不自动外连 |
| D0 与统一判题 | 用同一原文走直连回传、Bash、Windows PowerShell 和粘贴，验证同判定；用错文件、401、3xx、超时、截断和无正文分别验证不会产生可误导入的结果。测试零配置和可选 Key，核对多用例关联 |
| 栈和资源 | 验证 Java 21、Boot/MVC、SQLite 驱动与迁移工具、Schema 库、SSE 库的兼容和许可证；验证 2 核 2 GB 的运行余量与 SQLite 恢复。正式界面开发前核对可用的 Design Token |
| [M6-03 目标机负载](validation/M6-03.md) | 1、5、10 并发各 5 分钟，以及 10 并发 30 分钟覆盖一次手动触发的每日备份服务，91,180 笔 Mock 事务零错误。未见 OOM 或 SQLite 锁错误。定时器自动触发未验证。 |
| 视觉题 | 验证实际模型支持图片 content parts、平台题图素材和请求大小限制；同一图文快照可直连与离线导出。通不过就保留样题设计，推迟正式发布 |

## MVP 验收项

- 题目与草稿。文字题 001/002 走同一页面，预览与 payload 一致，i18n、切换运行方式、断网和题目升级都保留对应草稿与历史，越权或非法样例绑定由后端拒绝。
- 判题。正常 JSON 与标准空白通过解析，围栏、附文、多值、重复键、错误类型失败。检查数组顺序规则、参考字段不计分和金额类型，区分格式错、答案错与传输故障。
- 模型。覆盖兼容普通响应、SSE 跨包 UTF-8 与多行事件、完整结束、空响应、断流、过大、取消、超时、401/404/429/5xx。故障保留页面内片段，普通运行不判题。刷新不重新触发推理。
- 安全。账号隔离、CSRF、CSP/XSS、密钥生命周期和客户端配置隔离、日志脱敏、导入与 REST 大小上限、题图 MIME/大小及 Schema 无远程读取。浏览器按冻结版本判题，服务端核对题目版本、检查项 ID 和提交状态。
- 记录与部署。验证快照不可变、结果提交重试、归档幂等、并发与过期、掉线重取已有结果，以及同规格主机测量和备份恢复。

> 文字题 001/002 先发布。视觉题 003 单独走 POC-07 和发布验收（DECISIONS D10）。

## M4 本地验收（账号、会话与数据生命周期）

| 项 | 本机结果（2026-11-27，分支 `codex/m4`；已推送，经 PR #1 合入 `master`） |
|---|---|
| 后端 `./mvnw -B -ntp clean verify` | 退出 0，125 项通过 |
| 前端类型检查、单测、构建 | `npm run typecheck` 0；`npm test` 43/43；`npm run build` 0 |
| 既有 M1–M3 Chrome E2E | `npm run test:e2e` 退出 0，13 组 PASS（未设置 `PROMPTLAB_V1_JAR`，未执行旧库升级组） |
| 多账号浏览器 E2E | `npm run test:accounts` 退出 0：两个预建账号在独立浏览器上下文中互不可见；同一账号两个上下文触发 revision 冲突并可采用服务端版本；退出后会话失效，重新登录后草稿仍在；错误密码返回统一提示 |
| 未覆盖 | 留存清理后的浏览器可见性、停用账户的浏览器表现、备份恢复的页面读取（由后端测试与打包冒烟覆盖）；真实 HTTPS、跨标签会话（M6/M7）；“复制旧版草稿到当前版”与“覆盖服务端版本”的浏览器用例尚未自动化；设置页（locale、编辑器偏好）前端尚未接入；单独删除草稿端点尚未交付 |

## 初始实验参数（待确认/实测）

| 参数 | 建议起点 |
|---|---|
| 单次完整模型正文 UTF-8 | 256 KiB |
| 导入响应 JSON / 累计 SSE 解码字节 | 1 MiB |
| 单个 SSE 事件 | 256 KiB |
| 总时长 / 首个有效响应 / 空闲 | 180 / 30 / 30 秒 |
| 单页面运行 | 1 |
| JSON 深度 / 单数字字符数 | 64 / 128 |
| 题图 | 单图 512 KiB；实际图文 payload 另设上限 |
| API body | 按 endpoint 明确字节限额，JSON 转义开销与正文分开考虑 |
| JVM | Xms128m/Xmx512m 初始实验；实际 RSS 非仅堆内存 |
| SQLite | 小连接池（候选 2–4）；按压测验证 |

以上仅实验预算。浏览器流按实际接收字节限额，不信任 Content-Length 或 max_tokens；D0 先检查 File.size，再检查正文实际字节。服务端对原文和请求独立限额。

## 最小判题 fixture 矩阵

样题 002 Case 1 正确数组为 5/false,6/true,7/true,11/true,12/true,13/false。

| 输入变体 | 预期 |
|---|---|
| 正确对象 / 标准 JSON 空白 / 数组倒序 | PASSED |
| Markdown 围栏、附文、两个 JSON 值、尾随逗号、注释、重复对象键、NaN | FORMAT_ERROR |
| 缺 cases、非数组、额外字段、布尔字符串、length 非整数 | FORMAT_ERROR |
| 缺 length 13、重复 length、额外 length 14、5 判 true | WRONG_ANSWER |
| 超限深度或正文 | 拒绝/限额故障；不得判为 PASSED |
| 样题 001 缺可选参考字段 | PASSED（格式通过，不评价角色） |
| 样题 003 total 为 "68.5" / "68.00" | FORMAT_ERROR / WRONG_ANSWER（视觉发布后） |

## 发布验收分层

- 单元：消息组装、模板边界、判题、URL、安全策略、导入与 SSE 解析。
- 集成：真实 SQLite 临时库、迁移、鉴权/CSRF、越权、幂等、原子终态与快照不可变。
- E2E：mock 模型成功/故障、D0、草稿冲突、刷新、语言切换、历史归档。真实网关测试另列，不在默认 CI 扣费。
- 发布：目标规格资源测试、备份恢复、HTTPS、权限、日志轮转、回滚、无生产调试端点。未完成 M4/M6 不公开服务。
