# 015 Bash 脚本超限分块响应的文件约束

**状态** `FIXED`

指南支持 curl 7.76.0 起的版本，分块响应无 `Content-Length` 时需要独立的文件大小约束。Bash 示例用 1 MiB 文件软限制保护临时响应文件，只有下载和状态检查成功后才发布 `response.json`。

macOS curl 8.7.1 与 Debian 12 curl 7.88.1 的本地 Mock 均验证了 1 MiB 恰好可发布、超出 1 字节退出 1、没有响应文件且清理临时文件。Windows 仍未验证。见 [POC-06](../validation/POC-06.md)。
