# 019 · Lab 反代后的每 IP 限频待核验

状态：OPEN，待部署侧核验

`AuthController` 将 `HttpServletRequest.getRemoteAddr()` 传给 `LoginLimits`。注册限额为每来源每分钟 5 次，登录限额为每来源每分钟 60 次。登录另有每邮箱每分钟 8 次以及最多两个并行密码校验。

仓库的 `application.properties` 将后端绑定到 `127.0.0.1`。仓库未提供 Lab 生效的 Nginx 转发规则或 systemd 实例的转发头参数，故无法从当前 checkout 确认线上客户端地址。Spring Boot 4.1.3 的配置元数据给出的键是 `server.forward-headers-strategy` 和 `server.tomcat.remoteip.remote-ip-header`，其中 `remoteip` 连写。

本地 `M7IntegrationTest` 使用真实 HTTP 和嵌入式 Tomcat，以相同的 loopback 对端代表受信任的代理。测试显式启用 `native`，读取 `X-Forwarded-For`，并只配置 `127.0.0.1/32` 为内部代理。两个认证端点分别验证同一转发地址耗尽配额时返回 `429 RATE_LIMITED`，另一个转发地址仍使用独立配额。测试覆盖 Spring Boot 与 Tomcat 的请求链路，转发头由本地测试客户端提供。2026-11-28，两个限频用例随 Java 21 离线全量构建通过。

部署侧待确认实际生效的 `SERVER_FORWARD_HEADERS_STRATEGY=native`、`server.tomcat.remoteip.remote-ip-header=X-Forwarded-For`，以及 Tomcat 的内部代理名单是否仅包含预期代理。还须核对公网入口对外部转发头的处理、Nginx 实际传给后端的来源以及后端端口的可达边界。若有多级代理，需以该环境实际的可信链核验。最终以受控的不同客户端来源在实际反代链路中验证配额隔离。此次审查只运行本地验证。

参考 [Spring Boot 嵌入式 Web 服务器文档](https://docs.spring.io/spring-boot/4.0/how-to/webserver.html) 和 [Tomcat Remote IP Valve 文档](https://tomcat.apache.org/tomcat-11.0-doc/config/valve.html#Remote_IP_Valve)。
