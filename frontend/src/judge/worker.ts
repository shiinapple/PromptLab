import { grade, type Plan } from './judge.ts'

self.onmessage = ({ data }: MessageEvent<{ raw: string; plan: Plan }>) => {
  try {
    self.postMessage(grade(data.raw, data.plan))
  } catch {
    self.postMessage(null)
  }
}
