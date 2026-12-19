# 部署、发布与巡检

适用于单台 Linux 主机（lab：2 核 2 GiB）。主机 Nginx 终止 HTTPS，Spring Boot 只监听 `127.0.0.1:18080`，SQLite 在本地盘。所有命令以 root 执行。

## 目录布局

```
/opt/promptlab/
  releases/<时间戳>-<提交>/   每次发布一个只读目录：prompt-practice.jar、frontend/、deploy/
  current -> releases/<id>     当前版本（原子切换的符号链接）
  data/                        数据库，属主 promptlab，仅此目录可写
  backups/                     每日备份（700）
/etc/promptlab/runtime.env     应用与备份共用的环境文件
/etc/promptlab/mail.env        应用和巡检读取的 SMTP 配置（可选，600）
/etc/promptlab/check.env       巡检配置（告警邮箱或 webhook，600）
```

`runtime.env` 示例：

```ini
PROMPTLAB_JAR=/opt/promptlab/current/prompt-practice.jar
PROMPT_PRACTICE_DB_PATH=/opt/promptlab/data/prompt-practice.sqlite3
PROMPTLAB_BACKUP_DIRECTORY=/opt/promptlab/backups
# JAVA_OPTS=-Xms128m -Xmx512m -XX:+ExitOnOutOfMemoryError
```

## 首次安装

1. 建账号与目录：`useradd --system --home /opt/promptlab --shell /sbin/nologin promptlab`，`install -d -o promptlab -g promptlab -m 700 /opt/promptlab/data /opt/promptlab/backups`。
2. 写好 `/etc/promptlab/runtime.env`（root:promptlab，640）。
3. 在开发机打包并上传：`deploy/release/package.sh` 输出 `dist-release/promptlab-<id>.tar.gz`，`scp` 到主机。
4. 先解包一次拿到脚本：`tar -xzf promptlab-<id>.tar.gz -C /tmp`，然后安装单元文件：
   ```sh
   cp /tmp/<id>/deploy/systemd/promptlab.service /tmp/<id>/deploy/sqlite/promptlab-backup.* \
      /tmp/<id>/deploy/monitor/promptlab-check.* /etc/systemd/system/
   systemctl daemon-reload && systemctl enable promptlab.service
   ```
   主机上 Java 不在 `/usr/bin/java` 时，用 `systemctl edit promptlab.service` 覆盖 `ExecStart`。
5. 发布：`/tmp/<id>/deploy/release/release.sh promptlab-<id>.tar.gz`。
6. 启用备份与巡检：`systemctl enable --now promptlab-backup.timer promptlab-check.timer`。
7. Nginx 按 [deploy/nginx/lab.conf](../../deploy/nginx/lab.conf) 配置（必须转发 `X-Forwarded-For`，否则限流按 127.0.0.1 计）。

从旧布局（JAR 直接放在 `/opt/promptlab/`）迁移：先把 `PROMPTLAB_JAR` 改为 `current/` 下的路径，再执行一次 `release.sh`。首次发布没有上一版本，失败时不会自动回滚，需手动恢复旧 `PROMPTLAB_JAR`。

## 上线前检查

发布包必须同时包含对应前端与后端。本次 COMPLETED 新增必填 judgement。切换后让已打开的页面刷新再提交，旧页面缺少成绩会被拒绝。回滚时也要配对恢复。构建机需 Java 21、Node 22.12+、Chrome、Python 3、Bash 和 zsh。打包脚本先执行后端验证、前端类型检查和单测，再对构建结果运行三个浏览器套件。CI 不会直接部署。

1. 比对目标主机 current 链接、RELEASE、实际 JAR 与构建产物的摘要。旧版日期和前端脚本片段不足以证明后端版本。
2. 在主机检查 Nginx 配置，确认真实来源地址、限频和日志文件权限。模板访问日志只保留时间、方法、状态、字节数和耗时。错误日志与 journal 需另行抽查。用两个独立来源验证限频互不影响。
3. 邮件默认关闭。按[示例](../../deploy/systemd/mail.env.example)在主机填写 SMTP 和公开域名，权限 root:root 0600。启用后重启应用，检查 auth/options，再用专用测试邮箱验证送达、域名、过期与单次使用。注册直接登录，验证邮件不阻塞练习。无需在主机配置模型 Key。
4. 核对最近备份能在独立目录恢复。准备好旧前端、旧 JAR 和匹配的数据库版本。回滚到注销前的备份时应先隔离数据库并复核已删除账号，避免旧数据重新对外可见。
5. 在 HTTPS 页面用测试账号完成注册、引导、练习、退出重登、历史、注销。模型实测另行授权。记录浏览器、网关、调用模式与结果，不保存凭据。

## 日常发布

```sh
/opt/promptlab/current/deploy/release/release.sh /root/promptlab-<id>.tar.gz
```

**注意：备份目录只保留最新 7 份（含发布前备份和手动备份）。** 密集发布会更快挤掉旧备份。换库和额外临时副本需登记，确认恢复成功后及时清理，最长保留 14 天。

依次：解包 → 通过 `promptlab-backup.service` 做发布前备份（服务失败或未发现新增的非空备份文件时不切换）→ 切换 `current` → 重启 → 90 秒内轮询 `/api/health`。健康检查不过会自动切回上一版本并以非零退出。保留最近 5 个版本。

## 回滚

```sh
/opt/promptlab/current/deploy/release/rollback.sh             # 回到上一版本（只换代码）
/opt/promptlab/current/deploy/release/rollback.sh <id>        # 回到指定版本
/opt/promptlab/current/deploy/release/rollback.sh --with-db   # 同时恢复发布前备份
```

旧版本能读新版本迁移后的库时只换代码即可（Flyway 默认忽略未来版本的迁移）。迁移不兼容时用 `--with-db`：先在隔离目录校验发布前备份，再停服换库。被替换的库与 WAL 文件保留在 `data/replaced-<时间>/`，发布后新增的数据需要从那里人工核对。

## 巡检与告警

`promptlab-check.timer` 每 5 分钟运行 [promptlab-check.sh](../../deploy/monitor/promptlab-check.sh)：健康接口、数据盘用量（默认 ≥85%）、最新备份年龄（默认 ≥26 小时）、备份任务失败、应用日志中的 ERROR。问题集合变化时推送一次，持续失败每 6 小时重复，恢复时再推送一次。配置见 [check.env.example](../../deploy/monitor/check.env.example)，支持企业微信、钉钉、飞书和通用 `{"text":…}` webhook；也可改用邮件告警。两种渠道都未配置时只写 journal（`journalctl -u promptlab-check`）。

使用邮件告警时，在 `/etc/promptlab/check.env` 里设置单个 `ALERT_EMAIL_TO`，移除 `ALERT_WEBHOOK_URL`。更新 `promptlab-check.service` 后执行 `systemctl daemon-reload`。巡检脚本使用 Python 3 标准库读取服务注入的 SMTP 配置，强制 STARTTLS 并校验证书，应用停机时仍可发信。SMTP 配置只写入 `/etc/promptlab/mail.env`，不放入备份服务共用的环境文件。投递失败时保留上次通知状态，下次巡检重试。验证告警和恢复时使用独立的 `STATE_FILE` 与测试站点名，避免污染正式巡检状态。


巡检发现 data 下的 replaced-* 或 restore-* 目录超过 13 天会告警，不会自行删除。发送失败时保留上次成功状态，下个周期重试。外部手工副本需单独核对。可在仓库根目录运行 `bash deploy/monitor/test-check.sh` 验证模拟告警状态变化。

## 本地发布脚本回归

执行 `bash deploy/release/test-release.sh`。使用临时目录和模拟服务，验证首次发布、生成新备份后切换、健康失败自动回滚、缺少新备份拒绝切换和手动版本回退。这里没有启动真实服务或替换数据库。线上仍需独立验证主机权限、systemd 和恢复结果。

## 演练记录（2026-12-01，本机容器，非 lab）

用真实 JAR 和替身 `systemctl`（后台进程管理）演练，全部符合预期：首次发布健康；第二次发布前生成备份并切换成功；故意放入损坏 JAR 的第三次发布在健康检查超时后自动切回第二版（退出 1）；`rollback.sh` 回到第一版；`rollback.sh --with-db` 校验并换入发布前备份，旧库保留在 `replaced-*`，服务健康。巡检脚本用替身 journal/systemctl 和本地 webhook 验证了缺备份、恢复、多项同时失败三种告警及去重。

未验证：真实 systemd 单元（含沙箱选项与 `MemoryMax`）在 lab 上的启动、`lab.conf` 的 `nginx -t`、真实 webhook 送达。
