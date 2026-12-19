# REST API 与错误协议

架构评审建议。路径均为与 SPA 同源的 `/api`，业务请求使用 UTF-8 JSON，用户私有响应禁缓存。首版由同一发行版交付前后端；对现有字段只作兼容演进，出现独立调用方或不可兼容升级再评估 URL 版本。服务端请求 DTO 拒绝未知字段及超限，响应客户端容忍新增字段。

## 端点

| 阶段 | 方法与路径 | 请求与响应 |
|---|---|---|
| M0 | GET /api/health | 200 最小就绪状态，未就绪 503；不含构建配置、数据路径或诊断详情 |
| M1/M3 | GET /api/problems | 当前发布的题目摘要与版本，list 返回 `items`；M1 仅 002。可选 `locale` 查询参数（同上，缺省 `zh-CN`，其他值返回 400 `INVALID_LOCALE`），`title` 按该语言返回。 |
| M1/M3 | GET /api/problems/{problemId} | 题目、当前版本、公开用例、编辑槽、预览模板和受信资产引用；按 zh-CN/en 返回展示文本。可选 `locale` 查询参数（`zh-CN` 或 `en`，缺省 `zh-CN`；其他值返回 400 `INVALID_LOCALE`）。响应含 `locale`、`outputMode`、可选 `schema`、`cases[].assertions` 与可选 `i18n.hint`。 |
| M1 | POST /api/runs（测试全部用例时由前端逐个用例调用，见 D21，接口不变） | `Idempotency-Key` 请求头，正文含 problemId、version、caseId、mode、slots、受限 requestParams；201 + Location，返回 runId、冻结消息、参数、status、expiresAt。相同意图重试 200。 |
| M1 | POST /api/runs/{runId}/result | 提交完整正文或明确的故障/取消；200 返回终态与 feedback，重试与并发见数据模型。 |
| M1 | GET /api/runs/{runId} | 本人快照与状态，已判题时含原文、verdict 和 checks。 |
| M4 | GET /api/auth/csrf | 同源返回 token 与 headerName，允许匿名初始化会话。 |
| M4 | POST /api/auth/login；POST /api/auth/logout | 登录接收 email、password，成功 204；退出使会话失效并返回 204。两者校验 CSRF。 |
| M7 | POST /api/auth/register | 邮箱与密码注册（密码 12–256 字符）；启用邮件时异步发送验证邮件，验证不影响使用；成功返回空正文 201 并直接建立会话。校验 CSRF，按来源 IP 每分钟 5 次限频；非法输入 400 `INVALID_REGISTRATION`，邮箱已存在 409 `EMAIL_ALREADY_EXISTS`。 |
| M4 | GET /api/me | 用户标识、显示信息与 `emailVerified`。无有效会话返回 401。 |
| 邮件 | GET /api/auth/options | 匿名可读，返回 `{ "mail": boolean }`，前端据此显示“忘记密码”和验证提示。 |
| 邮件 | POST /api/auth/email/verify | 匿名可调，正文 `{ token }`，成功 204；无效、已用或过期 400 `TOKEN_INVALID`。 |
| 邮件 | POST /api/auth/email/resend | 需登录，202；已验证或 60 秒内已发过则不再发送。 |
| 邮件 | POST /api/auth/password/forgot | 匿名可调，正文 `{ email }`，始终 202，不暴露邮箱是否注册；同一账号 60 秒内最多一封。 |
| 邮件 | POST /api/auth/password/reset | 匿名可调，正文 `{ token, password }`，成功 204 并撤销该账号全部会话（需重新登录），同时视为邮箱已验证；密码不合规 400 `INVALID_PASSWORD`（不消耗链接），链接无效 400 `TOKEN_INVALID`。 |
| 账号资料 | PATCH /api/me | 正文 `{ displayName }`，去空白后最多 40 个字符，空串清除昵称；返回资料（含 `displayName`）；不合法 400 `INVALID_PROFILE`（迁移 V62 新增 `users.display_name`）。 |
| 账号资料 | POST /api/me/password | 正文 `{ currentPassword, newPassword }`，成功 204，其他设备的会话被撤销、当前会话保留；当前密码错 401 `INVALID_CREDENTIALS`，新密码不合规 400 `INVALID_PROFILE`。 |
| 账号资料 | POST /api/me/email | 正文 `{ email, password }`，需当前密码；邮箱被他人占用 409 `EMAIL_ALREADY_EXISTS`；成功后验证状态清零并作废旧验证令牌；邮件启用时向新地址发验证邮件，未启用时只改邮箱。 |

邮件相关端点都校验 CSRF，按来源 IP 共享每分钟 10 次限频（429 `RATE_LIMITED`）；邮件未启用时返回 404 `MAIL_DISABLED`。链接为 `<public-url>/#verify=<token>` 或 `#reset=<token>`：令牌放在片段里，不进服务器和 Nginx 日志，前端读取后立即从地址栏移除。令牌 32 字节随机数，库里只存 SHA-256；验证链接 24 小时、重置链接 30 分钟有效，单次使用，新链接替换同类旧链接。

| M4 | GET/PATCH /api/settings | 读取或更新 locale 与允许的编辑器偏好。`locale` 仅接受 `zh-CN` 或 `en`，其他值（含非字符串）返回 400 `INVALID_LOCALE`。PATCH 返回保存后的记录。 |
| M4 | GET/PUT/DELETE /api/problems/{problemId}/draft | GET 可带 version，缺省取当前版，无草稿返回 `draft: null`。PUT 明确 version、caseId、slots、revision，创建返回 201，更新 200。旧版草稿可读取并复制到当前版。 |
| M4 | GET /api/problems/{problemId}/runs | 本人跨版本历史，按时间倒序分页，列表只含摘要。 |
| M4 | POST /api/submissions；GET /api/submissions | 传 runId 归档已判题运行，201 或幂等 200；分页查看本人归档。 |
| M4 | DELETE /api/submissions/{submissionId} | 移除本人归档标记，成功 204。 |
| M6 | 账号删除（D20） | `POST /api/account/deletion` 立即删除当前账户及关联数据并撤销会话，成功 204；需会话与 CSRF。删除后该账户的会话与业务接口返回 401，重新登录失败。无 GET 与撤回接口。 |

M1 到本地 M3 使用显式本地测试主体。M4 生产形态下，除健康、获取 CSRF、登录与自助注册（M7，`POST /api/auth/register`）入口外，业务 API 需要会话。注册入口同样校验 CSRF；其 `400 INVALID_REGISTRATION` 仅表示邮箱和密码规则校验失败，请求解析错误与未知字段仍沿用通用错误码。列表规模增长时采用 `limit` 与不透明 `cursor`，返回 `{items, nextCursor}`。游标绑定排序与筛选，读取始终带当前主体。运行详情与列表字段各自白名单，列表不返回模型原文或完整快照。

## M4 设置、草稿与列表

- `GET /api/settings` 返回 `{locale, editorPrefs, updatedAt}`。首次读取的默认值分别为 `zh-CN`、空对象和 `null`。PATCH 的 `locale` 非法时返回 400 `INVALID_LOCALE`（见下方错误表）；PATCH 合并已保存的偏好，允许 `fontSize`（12–32 的整数）、`tabSize`（2–8 的整数）和 `wordWrap`（布尔值）。
- GET 草稿返回 `{draft, revision}`。DELETE 提交 `{version, revision}`，清空正文并推进 revision，防止其他标签回写过期内容。草稿对象，字段为 `problemId`、`version`、`caseId`、`slots`、`revision` 和 `updatedAt`。已发布的不同版本可各自读写，复制由客户端主动提交到目标版本。草稿未创建时，revision 冲突返回 `details.serverRevision: 0`。
- 运行历史和归档列表都支持 `limit`（默认 20，最大 100）和 `cursor`。历史按运行创建时间与运行 ID 倒序，归档按归档时间与归档 ID 倒序。同一游标限同一账号和列表筛选，进程重启后从第一页开始。无下一页时，`nextCursor` 为 `null`。
- 两种列表的摘要字段一致，包含运行、题目及用例标识、模式、状态、判题结果、运行时间与归档标识/时间。POST 归档返回 `{submissionId, runId, submittedAt}`。

## 全用例测试批次（建议，待确认）

本节是供评审的契约草案。D05、D21 中每个公开用例对应一条运行，直连按顺序执行，手动模式为一次复制终端命令和一次粘贴提交（前端聚合，见 D21、D23）。拟调整的是批次由服务端创建和记录。实际推理仍由客户端或用户工具执行，结果仍通过 `POST /api/runs/{runId}/result` 逐条提交。

| 方法与路径 | 建议契约 |
|---|---|
| `POST /api/batches` | 需要会话、CSRF 和 `Idempotency-Key`。请求字段为 `problemId`、`version`、`mode`、`slots`、可选 `requestParams`（沿用单运行接口的校验，当前只接受空对象）。`caseId` 和 `batchId` 属于未知字段。首次创建要求当前发布版本，服务端按题目 `cases` 顺序在一个事务内创建全部快照及运行。成功返回 `201` 和 `Location: /api/batches/{batchId}`。 |
| `GET /api/batches/{batchId}` | 返回 `{batchId, problemId, version, mode, createdAt, caseCount, runs}`，其中 `caseCount` 为创建时冻结的用例总数。`runs` 按原用例顺序列出仍保留的成员，每项含 `runId`、`caseId`、`status`、`verdict`、`expiresAt`、`finishedAt`，判题尚无结果时 `verdict` 为 `null`。通过 `GET /api/runs/{runId}` 查看单条运行的完整快照与判题明细。批次不存在或属于其他账号时返回 `404 RESOURCE_NOT_FOUND`。 |
| `GET /api/problems/{problemId}/runs` | 每条运行摘要增加 `batchId`。既有运行和继续通过 `POST /api/runs` 创建的单条运行返回 `null`。排序、游标和分页粒度继续按运行处理。同批成员可能跨页，前端可按 `batchId` 合并行，并通过批次详情补齐尚未加载的成员。 |

创建响应为 `{batchId, problemId, version, mode, createdAt, caseCount, runs}`。`runs` 按 `cases` 顺序返回，每项含 `runId`、`caseId`、`messages`、`requestParams`、`status` 和 `expiresAt`，供客户端直接执行或导出。创建和读取响应均为私有、禁缓存。归档仍通过 `POST /api/submissions` 按 `runId` 操作。

批次幂等键按当前账号和创建端点隔离。同键、同规范化请求返回 `200` 和原批次及原运行 ID，运行状态反映读取时的状态。幂等命中优先于当前发布版本校验，同键不同意图返回 `409 IDEMPOTENCY_CONFLICT`。按原留存规则清理过部分成员后，批次详情仍返回保留的成员，原创建意图的重试返回 `410 BATCH_RUNS_PRUNED`，避免将不完整的回包当成可执行的新批次。

### 备选方案与取舍

备选为保留现有创建流程，在 `POST /api/runs` 增加可选 `batchId`，由前端为一次测试生成并在各用例请求中复用。历史接口同样返回 `batchId`。

| 比较项 | 服务端批次接口（推荐） | 客户端生成 `batchId` |
|---|---|---|
| 幂等 | 一个键对应整个测试意图；一次重试恢复原批次和全部运行 ID。 | 每个用例仍需持有自己的幂等键；客户端需要记录运行清单并补发失败或响应丢失的请求。 |
| 归档 | 归档仍按运行处理，批次有独立的账号归属和原成员数量。部分成员按期清理后，剩余归档可继续关联批次。 | 归档仍按运行处理，标签可以关联仍存在的成员；仅凭同标签的运行无法判断用例缺失是未创建还是已清理。 |
| 跨用例一致性 | 服务端统一冻结同一版本、模式和输入，按用例顺序原子写入。 | 每个用例单独提交，允许部分成功；要防止同一标签混入不同题目、版本或输入，还需服务端另行校验。 |

推荐方案为一次测试提供明确的创建结果和查询入口，代价是新增两个端点及持久化批次记录。备选的改动更小，适合只需要给历史条目加标签的场景。迁移与留存细节见[批次数据模型草案](DATA_MODEL.md#全用例测试批次建议待确认)。

## 运行载荷示例

创建运行。调用方为一次显式操作生成随机幂等键，并在网络重试时复用。题库固定自然语言输入与允许的参数；完整上游请求由客户端基于返回快照组装，模型 ID 可在 D0 外部工具中显式替换。新运行要求当前发布版本，创建重试优先从既有 run 恢复冻结意图及其版本，再校验是否相同，旧版本退休不能破坏重试。

```json
{
  "problemId": "002",
  "version": 2,
  "caseId": "case-1",
  "mode": "D0",
  "slots": {"user": "{{requirement}}\n只输出符合题面约束的 JSON。"},
  "requestParams": {}
}
```

提交结果时 `status` 是按类型分支的请求字段：

| 分支 | 接收字段 | 处理 |
|---|---|---|
| COMPLETED | `rawOutput` 与 `judgement` 必填，可选 `reported` | UTF-8 有界正文；普通格式错误与答案错误均生成已完成判题。D0 粘贴在 UI 显式确认完整。 |
| FAILED | `failureCode` 必填、可选 `reported` | 稳定枚举，例如 TIMEOUT、UPSTREAM_ERROR、TRUNCATED、PROTOCOL_ERROR；无正文、无判题。 |
| CANCELED | 可选 `reported` | 服务端保存取消状态，无正文、无判题。 |

`judgement` 包含 verdict、整数 score 与 checks，检查项总计最多 64 KiB。服务端校验运行绑定的检查项 ID 与状态，记录客户端来源和规则摘要，历史不重算。具体约定见[练习契约](../tasks/UNIFIED-PRACTICE.md)。

`reported` 可包含有界的 modelId、安全枚举 finishReason、非负 durationMs 与 token 计数，缺失即未知。D0 模型标识可手填，测量条件可不同；不接收上游 URL、认证头、响应外壳、部分输出和规则覆写字段。响应使用 `status` 表示运行状态，以 `verdict` 和 `checks` 表示判题反馈，GET 和 POST result 使用同一结果投影。[模型接入](MODEL_INTEGRATION.md) · [判题标签](JUDGE.md) · [状态机与事务](DATA_MODEL.md#状态并发与删除)

## M3 接口变更（待实现）

现在的实现只认题号 002 和槽名 `user`。M3 按下表调整，其余接口不变。任务见 [M3](../tasks/M3.md)。

| 接口 | 变更 | 任务 |
|---|---|---|
| POST /api/runs | `slots` 的键由题目决定。不是对象返回 400 `INVALID_REQUEST`；键集合与题包不一致返回 422 `INVALID_SLOT`；单个值上限仍为 8 KiB。题号不在发布清单返回 404 | M3-02、M3-03 |
| GET /api/problems | `items` 列出发布清单中的全部题目，按 `problemId` 升序；每项为 `problemId`、`version`、`title`、`category`、`difficulty` | M3-03 |
| GET /api/problems/{problemId} | 发布清单中的题目都可读。`cases[]` 增加 `grading`：该用例 `assertions` 为空时是 `STRUCTURE_ONLY`，否则是 `RULES`。`cases[].checks` 为 `[{id, label}]`，给出每条业务检查在请求语言下的显示名称：断言可带 `label: {"zh-CN", "en"}`（两种语言都必须非空），缺省时由后端按断言操作生成。页面不接收断言规则与期望值 | M3-03 / P2 |
| GET /api/problems/{problemId}?version=N | 新增可选参数。允许 1 到当前发布号之间实际存在的版本；高于发布号或不存在返回 404；不是正整数返回 400 `INVALID_REQUEST`。响应增加 `publishedVersion` | M3-04 |
| GET /api/problems/{problemId} | `cases` 按 `caseIds` 顺序返回全部公开用例 | M3-05 |

页面行为：

- 地址里 `?problem=001` 选题，缺省取列表第一项。带 `?run=` 时以运行记录的题号和版本为准。
- 恢复旧版本运行时，题面按该版本显示并标明“旧版本”。新建运行只能用当前版本，页面提供切回入口。
- `STRUCTURE_ONLY` 且 `PASSED` 时显示“JSON 格式通过；内容未自动评价”。前端不含任何具体题目的文案或检查 ID。

保持不变：幂等重试先按既有运行比对意图，再校验当前题包；判题按运行记录的题号、版本、`caseId` 和内容摘要加载规则；数据库结构沿用 V2。

## 错误响应

应用建议使用 Spring MVC ProblemDetail / `application/problem+json`，扩展稳定业务码、本地化键、受限字段详情与请求 ID。统一映射 MVC 异常和 Spring Security 的 401/403 入口。Nginx 自行产生的 413/502/503 等可返回非 JSON，API client 按 HTTP 状态回退提示，避免解析错误覆盖原始故障。[RFC 9457](https://www.rfc-editor.org/rfc/rfc9457.html)

```json
{
  "type": "about:blank",
  "title": "Conflict",
  "status": 409,
  "code": "DRAFT_REVISION_CONFLICT",
  "messageKey": "errors.draftRevisionConflict",
  "details": {"serverRevision": 4},
  "requestId": "example-request"
}
```

| HTTP | 代表业务码与语义 |
|---|---|
| 400 | INVALID_JSON、UNKNOWN_FIELD、INVALID_CURSOR、INVALID_IDEMPOTENCY_KEY、INVALID_LOCALE（`locale` 不是 `zh-CN` 或 `en`，用于题目查询参数与 `PATCH /api/settings`） |
| 401 | AUTH_REQUIRED、INVALID_CREDENTIALS |
| 403 | CSRF_INVALID、FORBIDDEN（全局权限不足） |
| 404 | RESOURCE_NOT_FOUND（含他人资源）；未知题目或运行 |
| 409 | VERSION_CHANGED、DRAFT_REVISION_CONFLICT、IDEMPOTENCY_CONFLICT、RESULT_CONFLICT、RUN_NOT_COMPLETED |
| 410 | RUN_EXPIRED（本人的过期运行提交）；查询仍可显示 EXPIRED，按策略清理后为 404 |
| 413 / 415 | PAYLOAD_TOO_LARGE、UNSUPPORTED_MEDIA_TYPE |
| 422 | INVALID_CASE、INVALID_SLOT、INVALID_RESULT（可解析的业务输入不符） |
| 429 / 503 | RATE_LIMITED、TEMPORARILY_UNAVAILABLE（受控负载或 DB 忙）；可用 Retry-After 表达重试时间 |
| 500 | INTERNAL_ERROR，记录请求 ID 并返回通用提示 |

M0 的 `GET /api/health` 在应用接受流量时返回 `200 {"status":"UP"}`。启动迁移完成后应用才进入就绪状态。应用拒绝流量时返回 `503 TEMPORARILY_UNAVAILABLE`。此接口读取应用就绪状态。M0 已覆盖 MVC 路由 404 `RESOURCE_NOT_FOUND` 和方法 405 `METHOD_NOT_ALLOWED`，405 保留 `Allow` 响应头。

`FORMAT_ERROR` 和 `WRONG_ANSWER` 是判题结果，符合 API 载荷约束的作答正常返回 200。错误详情只返回预先允许的字段路径、枚举或安全数值，不含原始请求内容、SQL、栈、内部配置、模型地址和凭据。

## 判题反馈与学习进度

| 端点 / 字段 | 说明 |
|---|---|
| `GET /api/problems/{id}` → `outputMode` | `json`、`json-lenient` 或 `text`，见 [JUDGE](JUDGE.md#判题模式) |
| `GET /api/problems/{id}` → `cases[].references` | 参考答案的 `[{id, label}]`，不含正文 |
| 运行 → `score` | 0–100 的加权得分；未判题时为 `null` |
| 运行 → `references` | `[{id, output, similarity}]`，参考答案正文与相似度，仅供对照，不影响判定；没有参考答案时为 `null` |
| 运行 → `checks[].status` | 新增 `WARN`（如 `FENCE_STRIPPED`），不影响判定 |
| `GET /api/progress` | 需登录。`{items: [{problemId, version, casesTotal, casesPassed, casesAttempted, lastAttemptAt, score}]}`：按每题当前发布版本统计已通过的公开用例数，`score` 为各用例最佳得分的平均值（有未完成的用例时为 null，lastAttemptAt 为最后一次完成时间的毫秒时间戳，未练习为 0）。只统计仍保留的运行，未归档运行按 D17 过期后不再计入 |

“运行全部用例”是前端功能：用同一个 Prompt 依次为每个公开用例创建直连运行并判题，每个用例单独调用一次模型，可以中途停止。

## 管理后台

展示覆盖接口见[题目热更新](PROBLEM_WEAK_UPDATE.md)。

仅 `PROMPT_PRACTICE_ADMIN_EMAILS`（逗号分隔，默认空）里的账号可用，其他账号一律 403；写请求同样需要会话 CSRF。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/admin/problems` | 已发布题目与未发布草稿：`problemId`、`publishedVersion`、`title`、`draftRevision` |
| GET | `/api/admin/problems/{id}/draft` | 草稿；没有草稿时返回 `revision: 0` 的起点（最新版本文件、版本号 +1；新题号用模板） |
| PUT | `/api/admin/problems/{id}/draft` | `{files, revision}`，revision 不一致返回 409 `DRAFT_REVISION_CONFLICT` |
| DELETE | `/api/admin/problems/{id}/draft` | 放弃草稿 |
| POST | `/api/admin/problems/{id}/draft/check` | `{files}`，不写库；返回 `{version, ok, error, fixtures[]}`（lint + 每个夹具过判题） |
| POST | `/api/admin/problems/{id}/draft/publish` | `{revision}`；校验不通过返回 422 `INVALID_PROBLEM`，通过则写入新的不可变版本并删除草稿 |
| GET | `/api/admin/problems/{id}/versions/{v}` | 某版本的原始文件与 `contentHash`，写回 `content/problems/<id>/v<v>/` 并登记 `hashes.json` 即可让 Git 与数据库一致 |

`files` 的键是包内相对路径：`problem.json`、`schema.json`、`i18n/zh-CN.json`、`i18n/en.json`、`cases/case-N.json`、`fixtures/case-N.json`；包里用不到的文件会被拒绝。发布的版本号由服务端决定（现有最大版本 +1），启动导入只会推进、不会回退已发布版本。
