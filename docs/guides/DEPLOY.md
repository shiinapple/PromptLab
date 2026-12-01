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
/etc/promptlab/check.env       巡检配置（含告警 webhook，600）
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

## 日常发布

```sh
/opt/promptlab/current/deploy/release/release.sh /root/promptlab-<id>.tar.gz
```

**注意：备份目录只保留最新 7 份（含发布前备份和手动备份）。** 发布前如要长期保留某份旧备份，先复制到备份目录之外；密集发布会更快挤掉旧备份。

依次：解包 → 通过 `promptlab-backup.service` 做发布前备份（失败则不切换）→ 切换 `current` → 重启 → 90 秒内轮询 `/api/health`。健康检查不过会自动切回上一版本并以非零退出。保留最近 5 个版本。

## 回滚

```sh
/opt/promptlab/current/deploy/release/rollback.sh             # 回到上一版本（只换代码）
/opt/promptlab/current/deploy/release/rollback.sh <id>        # 回到指定版本
/opt/promptlab/current/deploy/release/rollback.sh --with-db   # 同时恢复发布前备份
```

旧版本能读新版本迁移后的库时只换代码即可（Flyway 默认忽略未来版本的迁移）。迁移不兼容时用 `--with-db`：先在隔离目录校验发布前备份，再停服换库。被替换的库与 WAL 文件保留在 `data/replaced-<时间>/`，发布后新增的数据需要从那里人工核对。

## 巡检与告警

`promptlab-check.timer` 每 5 分钟运行 [promptlab-check.sh](../../deploy/monitor/promptlab-check.sh)：健康接口、数据盘用量（默认 ≥85%）、最新备份年龄（默认 ≥26 小时）、备份任务失败、应用日志中的 ERROR。问题集合变化时推送一次，持续失败每 6 小时重复，恢复时再推送一次。配置见 [check.env.example](../../deploy/monitor/check.env.example)，支持企业微信、钉钉、飞书和通用 `{"text":…}` webhook；未配置 webhook 时只写 journal（`journalctl -u promptlab-check`）。

## 演练记录（2026-12-01，本机容器，非 lab）

用真实 JAR 和替身 `systemctl`（后台进程管理）演练，全部符合预期：首次发布健康；第二次发布前生成备份并切换成功；故意放入损坏 JAR 的第三次发布在健康检查超时后自动切回第二版（退出 1）；`rollback.sh` 回到第一版；`rollback.sh --with-db` 校验并换入发布前备份，旧库保留在 `replaced-*`，服务健康。巡检脚本用替身 journal/systemctl 和本地 webhook 验证了缺备份、恢复、多项同时失败三种告警及去重。

未验证：真实 systemd 单元（含沙箱选项与 `MemoryMax`）在 lab 上的启动、`lab.conf` 的 `nginx -t`、真实 webhook 送达。
