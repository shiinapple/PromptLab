# 013 直连取消缺少上游计费提示

**状态** `FIXED`

直连运行取消后，`frontend/src/model/copy.ts` 告知用户已停止浏览器中的模型请求。现有文案缺少 Q15 选 B 要求的“不保证上游停止计费”。提示依据已补入[模型接入设计](../design/MODEL_INTEGRATION.md)。前端已修复：`frontend/src/model/copy.ts` 的 `CANCELED` 文案改为“已停止浏览器中的模型请求，不保证上游停止计费，请到模型服务商后台核对用量”（中英文）。

本地 SSE Mock 已验证半截正文和完成事件已进入缓冲区时的取消。Java 测试确认 `CANCELED` 不保存残缺正文、不判题。验证：`frontend` 下 `npm test` 67/67 通过（新增用例断言中英文文案，含“不保证上游停止计费”），`vue-tsc --noEmit` 与 `npm run build` 退出 0。未在浏览器页面中复验取消后的显示效果，这一项仍待做。
