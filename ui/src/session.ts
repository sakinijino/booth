// A pause replaces the network stream, not the transcript. Only a confirmed,
// successful new session is allowed to discard the previous transcript.
export type Phase = 'idle' | 'connecting' | 'live' | 'reconnecting' | 'paused' | 'stopping' | 'demo' | 'error'
export type Intent = 'pause' | 'restart' | 'stop'

export const labels: Record<Phase, string> = {
  idle: '已就绪', connecting: '正在连接', live: '翻译中', reconnecting: '正在重连',
  paused: '已暂停', stopping: '正在结束', demo: '字幕预览', error: '翻译异常',
}

export function newRun() {
  return {
    phase: 'idle' as Phase,
    intent: null as Intent | null,
    fresh: true,
    silent: false,
    detail: '',
    started: null as number | null,
    duration: 0,
  }
}
export type Run = ReturnType<typeof newRun>

export function elapsed(run: Run, now: number) {
  return run.duration + (run.started == null ? 0 : Math.max(0, now - run.started))
}

function freeze(run: Run, now: number) {
  run.duration = elapsed(run, now)
  run.started = null
  run.silent = false
}

export function connected(run: Run, now: number) {
  if (run.phase === 'stopping') return 'ignore'
  const fresh = run.fresh
  if (fresh) run.duration = 0
  run.started ??= now
  run.fresh = false
  run.detail = ''
  run.silent = false
  run.phase = 'live'
  return fresh ? 'replace' : 'append'
}

export function requestEnd(run: Run, intent: Intent, now: number) {
  freeze(run, now)
  run.phase = 'stopping'
  run.intent = intent
  run.detail = ''
}

export function finished(run: Run, now: number, error = '') {
  const intent = run.intent
  freeze(run, now)
  run.intent = null
  run.detail = error
  run.phase = error ? 'error' : intent === 'pause' ? 'paused' : 'idle'
  return !error && intent === 'restart'
}

export function primaryLabel(phase: Phase, ready: boolean, supported: boolean) {
  switch (phase) {
    case 'paused': return '继续'
    case 'stopping': return '请稍候'
    case 'idle': case 'error':
      if (!supported) return '预览字幕'
      if (!ready) return '配置翻译服务'
      return phase === 'error' ? '重试' : '开始翻译'
    default: return '暂停'
  }
}
