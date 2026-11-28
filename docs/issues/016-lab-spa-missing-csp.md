# 016 lab HTML 缺少 CSP 和 Referrer-Policy

**状态** `FIXED`

2026-11-28 带 `Origin: https://lab.shiinapple.cn` 请求 lab 根路径。HTTPS 返回 200 和 `Content-Type: text/html`，有 `X-Content-Type-Options: nosniff`，响应头未见 `Content-Security-Policy` 或 `Referrer-Policy`。

现有 `deploy/nginx/csp.conf` 在隔离 Nginx 中通过配置检查，设为 SPA 服务器的 include 后两个响应头都出现。目标环境应在实际返回 HTML 的位置核对生效配置和头部继承，修复后复查 HTTPS HTML 和页面功能。此次只发出了只读 HTTP 请求，未检查或修改目标机配置。

## 修复记录（2026-11-28，所有者确认后执行）

- 实际提供 lab 的是主机 Nginx 的 `/etc/nginx/conf.d/lab.conf`（服务 `/opt/promptlab/web`），不是 `app-proxy-1`。原规划所指的 Docker 容器当时未运行，`/opt/clipboard/app/nginx.conf` 中的 lab 占位块未生效。
- 备份：服务器 `/root/promptlab-016-20261128T165749Z/lab.conf.orig`（修改前的 lab.conf）。
- 改动：`/etc/nginx/promptlab-csp.conf` 为 `deploy/nginx/csp.conf` 的副本；`lab.conf` 的 443 server 块在 `add_header X-Content-Type-Options` 后加入 `include /etc/nginx/promptlab-csp.conf;`。
- 验证：`nginx -t` 通过后执行 `nginx -s reload`。`GET https://lab.shiinapple.cn/` 返回 200，并带 `Content-Security-Policy`（与 csp.conf 一致）和 `Referrer-Policy: no-referrer`。`/api/health` 返回 200。首页引用的 `/assets/*.js` 与 `*.css` 均 200 同源。Browser 打开首页，页面正常渲染，控制台无报错。
- 未做：未用真实模型网关验证 CSP 下的跨源请求（M6-02 的其余项仍待做）。
- 待决：`/opt/clipboard/app/nginx.conf` 与 `/opt/shiinapple-blog/config/nginx.conf` 中仍有旧的 lab 占位块（`location / { return 503; }`），且 Docker 容器当前全部未运行。本次未改动这两份文件，需所有者决定是否清理。
