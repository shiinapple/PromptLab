import { t } from '../i18n/locale.ts'

/** 手动运行用到的终端命令与输出解析。纯函数，不接触 Key，不发请求。 */

export type ManualRequest = { caseId: string; runId: string; request: unknown }
export type ManualOutput = { runId: string; rawOutput: string }

const REQUEST_EOF = 'PROMPTLAB_REQUESTS_EOF'
const PY_EOF = 'PROMPTLAB_PY_EOF'

/** 两种 shell 共用提示与环境变量名。只在用户明确选择时写入文件，不修改启动脚本。 */
export const SESSION_COMMAND = [
  'if [ -n "$ZSH_VERSION" ]; then',
  '  read -rs "k?API Key: "; echo',
  'else',
  '  read -rs -p "API Key: " k; echo',
  'fi',
  'printf "Model ID: "; read -r m',
  'printf "Chat Completions URL [https://api.openai.com/v1/chat/completions]: "; read -r u',
  'export PROMPTLAB_KEY="$k" PROMPTLAB_MODEL="$m" PROMPTLAB_BASE_URL="$' + '{u:-https://api.openai.com/v1/chat/completions}"',
  'unset k m u',
].join('\n')

export const SETUP_COMMAND = SESSION_COMMAND + '\n' + [
  '(umask 077; mkdir -p ~/.config/promptlab && touch ~/.config/promptlab/env && chmod 600 ~/.config/promptlab/env &&',
  'printf "export PROMPTLAB_KEY=%q\\nexport PROMPTLAB_MODEL=%q\\nexport PROMPTLAB_BASE_URL=%q\\n" "$PROMPTLAB_KEY" "$PROMPTLAB_MODEL" "$PROMPTLAB_BASE_URL" > ~/.config/promptlab/env)',
].join('\n')

/** 运行命令：把全部请求交给一段 Python，按顺序调用模型，最后在终端打印带 runId 的 JSON 数组。 */
export function runCommand(requests: ManualRequest[]): string {
  const body = JSON.stringify(requests.map(({ runId, request }) => ({ runId, request })), null, 2)
  if (body.split('\n').includes(REQUEST_EOF)) throw new Error('request body collides with heredoc marker')
  return [
    '(',
    'if [ -z "$PROMPTLAB_MODEL" ]; then source ~/.config/promptlab/env || exit 1; fi',
    'REQ=$(mktemp) || exit 1',
    'trap \'rm -f "$REQ"\' EXIT',
    'cat > "$REQ" <<\'' + REQUEST_EOF + '\'',
    body,
    REQUEST_EOF,
    'python3 - "$REQ" <<\'' + PY_EOF + '\'',
    PYTHON_RUNNER,
    PY_EOF,
    ')',
  ].join('\n')
}

const PYTHON_RUNNER = `import json, os, sys, urllib.request
items = json.load(open(sys.argv[1], encoding="utf-8"))
key, url, model = os.environ["PROMPTLAB_KEY"], os.environ["PROMPTLAB_BASE_URL"], os.environ["PROMPTLAB_MODEL"]
from urllib.parse import urlsplit
endpoint = urlsplit(url)
if (endpoint.scheme != "https" and not (endpoint.scheme == "http" and endpoint.hostname in ("localhost","127.0.0.1","::1"))) or endpoint.username or endpoint.password:
    sys.exit("Use an HTTPS or loopback endpoint")
class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None
opener = urllib.request.build_opener(NoRedirect)
out = []
failed = False
for item in items:
    try:
        body = dict(item["request"], model=model)
        req = urllib.request.Request(url, data=json.dumps(body).encode("utf-8"), method="POST",
            headers={"Content-Type": "application/json", "Authorization": "Bearer " + key})
        with opener.open(req, timeout=300) as resp:
            raw = resp.read(1048577)
            if len(raw) > 1048576: raise ValueError()
            choice = json.loads(raw)["choices"][0]
        value = choice["message"]["content"]
        if choice.get("finish_reason") != "stop" or not value.strip() or len(value.encode()) > 262144 or (key and key in value):
            raise ValueError()
        out.append({"runId": item["runId"], "rawOutput": value})
    except Exception:
        failed = True
        out.append({"runId": item["runId"], "failed": True})
print(json.dumps(out, ensure_ascii=False, indent=2))
sys.exit(1 if failed else 0)`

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
  const seen = new Set<string>()
  for (const item of data) {
    if (typeof item !== 'object' || item === null || typeof item.runId !== 'string' || (typeof item.rawOutput !== 'string' && item.failed !== true)) {
      throw new Error(t('每一项都需要 runId 和 rawOutput 两个字段。', 'Each item needs runId and rawOutput.'))
    }
    if (!runIds.includes(item.runId)) throw new Error(t('包含其他批次的结果，请只粘贴本次输出。','Unexpected run from another batch.'))
    if (seen.has(item.runId)) throw new Error(t('同一个用例出现了两次。', 'A case appears more than once.'))
    seen.add(item.runId)
    if (item.failed === true) continue
    if (!item.rawOutput.trim()) throw new Error(t('用例输出不能为空。','Case output cannot be blank.'))
    outputs.set(item.runId, item.rawOutput)
  }
  const missing = runIds.filter(id => !seen.has(id))
  if (missing.length) throw new Error(t(`缺少 ${missing.length} 个用例的输出。`, `Missing outputs for ${missing.length} case(s).`))
  return outputs
}
