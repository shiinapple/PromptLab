/** 解析接口正文；空正文（如 201 注册）返回 undefined，而不是抛出 JSON 解析错误。 */
export function parseBody<T>(text: string): T | undefined {
  return text ? JSON.parse(text) as T : undefined
}
