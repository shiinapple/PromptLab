/** 常见模型服务的预设：选一个就自动填好名称和 Base URL，用户只需再填 API Key。 */
export type ModelPreset = { id: string; /** [中文名, 英文名] */ name: [string, string]; base: string; /** 推荐的 Model ID，仅作为占位提示。 */ model: string; /** 本机服务（如 Ollama）不需要 Key。 */ local?: boolean }

export const MODEL_PRESETS: ModelPreset[] = [
  { id: 'deepseek', name: ['DeepSeek', 'DeepSeek'], base: 'https://api.deepseek.com/v1', model: 'deepseek-chat' },
  { id: 'openai', name: ['OpenAI', 'OpenAI'], base: 'https://api.openai.com/v1', model: 'gpt-4o-mini' },
  { id: 'moonshot', name: ['Kimi（月之暗面）', 'Kimi (Moonshot)'], base: 'https://api.moonshot.cn/v1', model: 'moonshot-v1-8k' },
  { id: 'qwen', name: ['通义千问（阿里云百炼）', 'Qwen (Alibaba Cloud)'], base: 'https://dashscope.aliyuncs.com/compatible-mode/v1', model: 'qwen-plus' },
  { id: 'zhipu', name: ['智谱 GLM', 'Zhipu GLM'], base: 'https://open.bigmodel.cn/api/paas/v4', model: 'glm-4-flash' },
  { id: 'siliconflow', name: ['硅基流动', 'SiliconFlow'], base: 'https://api.siliconflow.cn/v1', model: 'Qwen/Qwen2.5-7B-Instruct' },
  { id: 'openrouter', name: ['OpenRouter', 'OpenRouter'], base: 'https://openrouter.ai/api/v1', model: 'openai/gpt-4o-mini' },
  { id: 'ollama', name: ['Ollama（本机）', 'Ollama (local)'], base: 'http://localhost:11434/v1', model: 'llama3.2', local: true },
]

/** 按 Base URL 找回预设（用于下拉框回显）。 */
export function presetFor(base: string): ModelPreset | undefined {
  return MODEL_PRESETS.find(item => item.base === base.trim().replace(/\/+$/, ''))
}
