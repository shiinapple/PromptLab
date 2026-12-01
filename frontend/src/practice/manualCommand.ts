import { t } from '../i18n/locale.ts'

/** 手动运行用到的终端命令与输出解析。纯函数，不接触 Key，不发请求。 */

export type ManualRequest = { caseId: string; runId: string; request: unknown }
export type ManualOutput = { runId: string; rawOutput: string }

const REQUEST_EOF = 'PROMPTLAB_REQUESTS_EOF'
const PY_EOF = 'PROMPTLAB_PY_EOF'

/** 一次性设置：在终端里输入 Key、模型与接口地址，保存到本机配置文件，并让 ~/.zshrc 自动加载。 */
export const SETUP_COMMAND = [
  'mkdir -p ~/.config/promptlab && touch ~/.config/promptlab/env && chmod 600 ~/.config/promptlab/env',
  'read -rs "k?API Key（输入时不显示）: "; echo',
  'read -r "m?模型 ID（如 gpt-4o-mini）: "',
  'read -r "u?Chat Completions 接口地址（回车使用 https://api.openai.com/v1/chat/completions）: "',
  ': ${u:=https://api.openai.com/v1/chat/completions}',
  'printf "export PROMPTLAB_KEY=%q\\nexport PROMPTLAB_MODEL=%q\\nexport PROMPTLAB_BASE_URL=%q\\n" "$k" "$m" "$u" > ~/.config/promptlab/env',
  'grep -qF "promptlab/env" ~/.zshrc 2>/dev/null || echo "source ~/.config/promptlab/env" >> ~/.zshrc',
  'source ~/.config/promptlab/env && echo "已保存。之后打开新终端即可直接使用。"',
].join('\n')

/** 运行命令：把全部请求交给一段 Python，按顺序调用模型，最后在终端打印带 runId 的 JSON 数组。 */
export function runCommand(requests: ManualRequest[]): string {
  const body = JSON.stringify(requests.map(({ runId, request }) => ({ runId, request })), null, 2)
  if (body.split('\n').includes(REQUEST_EOF)) throw new Error('request body collides with heredoc marker')
  return [
    'source ~/.config/promptlab/env && REQ=$(mktemp) && cat > "$REQ" <<\'' + REQUEST_EOF + '\'',
    body,
    REQUEST_EOF,
    'python3 - "$REQ" <<\'' + PY_EOF + '\'',
    PYTHON_RUNNER,
    PY_EOF,
    // 先保存 Python 的退出码，再清理临时文件；子 shell 回传该码，避免粘贴到交互终端时 exit 关闭会话。
    'rc=$?; rm -f "$REQ"; (exit "$rc")',
  ].join('\n')
}

const PYTHON_RUNNER = `import json, os, sys, urllib.request
items = json.load(open(sys.argv[1], encoding="utf-8"))
key, url, model = os.environ["PROMPTLAB_KEY"], os.environ["PROMPTLAB_BASE_URL"], os.environ["PROMPTLAB_MODEL"]
out = []
for item in items:
    body = dict(item["request"], model=model)
    req = urllib.request.Request(url, data=json.dumps(body).encode("utf-8"), method="POST",
        headers={"Content-Type": "application/json", "Authorization": "Bearer " + key})
    with urllib.request.urlopen(req, timeout=300) as resp:
        choice = json.load(resp)["choices"][0]
    if choice.get("finish_reason") != "stop":
        sys.exit("运行 " + item["runId"] + " 未正常结束：" + str(choice.get("finish_reason")))
    out.append({"runId": item["runId"], "rawOutput": choice["message"]["content"]})
print(json.dumps(out, ensure_ascii=False, indent=2))`

/** 解析网页文字框里粘贴的内容：必须是 [{runId, rawOutput}]，且每个待判题运行都有且只有一条。 */
export function parseOutputs(text: string, runIds: string[]): Map<string, string> {
  let data: unknown
  try {
    data = JSON.parse(text)
  } catch {
    throw new Error(t('粘贴的内容不是有效的 JSON。请把终端输出的全部内容粘贴进来。', 'The pasted text is not valid JSON. Paste all of the terminal output.'))
  }
  if (!Array.isArray(data)) throw new Error(t('粘贴的内容应是一个 JSON 数组。', 'The pasted JSON must be an array.'))
  const outputs = new Map<string, string>()
  for (const item of data) {
    if (typeof item !== 'object' || item === null || typeof item.runId !== 'string' || typeof item.rawOutput !== 'string') {
      throw new Error(t('每一项都需要 runId 和 rawOutput 两个字段。', 'Each item needs runId and rawOutput.'))
    }
    if (outputs.has(item.runId)) throw new Error(t('同一个用例出现了两次。', 'A case appears more than once.'))
    outputs.set(item.runId, item.rawOutput)
  }
  const missing = runIds.filter(id => !outputs.has(id))
  if (missing.length) throw new Error(t(`缺少 ${missing.length} 个用例的输出。`, `Missing outputs for ${missing.length} case(s).`))
  return outputs
}
