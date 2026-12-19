# 022 D0 终端命令清理临时文件后掩盖 Python 失败退出码

**状态** `FIXED` · 2026-12-19 本地验证

临时文件在子 shell 退出时清理，Bash 和 zsh 的本地模拟测试均保留 Python 的失败退出码。

### 原始记录

## 复现与实际结果

在隔离的临时 HOME 中，用 `bash` 执行 `runCommand` 原样生成的命令。两条请求均发送至 127.0.0.1 的 Chat Completions mock，第一条返回 `finish_reason=stop`，第二条返回 `finish_reason=length`。Python 在 stderr 打印「运行 second-run 未正常结束：length」，stdout 为空，整条命令退出码为 0。

## 原因与期望

`frontend/src/practice/manualCommand.ts` 在 Python heredoc 后执行 `rm -f "$REQ"`。清理成功的退出码成为脚本最终退出码。预期清理临时文件后仍传播 Python 的非零退出码，让调用方能按退出状态判断此次运行失败，并在 stderr 定位对应运行 ID。

## 回归验证

`npm test` 中的 `manual-command-mock.test.mjs` 先断言错误包含运行 ID、stdout 为空且确实收到了两条请求，再断言非零退出。当前退出码断言失败。测试仅使用本机 mock 和测试凭据。
