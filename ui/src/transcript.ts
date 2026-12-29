export type CaptionEvent = {
  name: 'SourcePartial' | 'SourceFinal' | 'TranslationPartial' | 'TranslationFinal'
  text: string
  start_ms?: number
  end_ms?: number
}

export type SessionEvent = CaptionEvent
  | { name: 'Connecting' | 'SessionStarted' | 'Finished' | 'TtsSentenceStart' | 'TtsSentenceEnd' }
  | { name: 'Connected', logid?: string }
  | { name: 'Silence', silent: boolean }
  | { name: 'Reconnecting', attempt: number, delay_ms: number, reason: string }
  | { name: 'Fatal', message: string, logid?: string }

export type Entry = {
  id: number
  source: string
  translation: string
  sourceFinal: boolean
  translationFinal: boolean
  interrupted?: boolean
  start_ms?: number
  end_ms?: number
}

// AST sends deltas for 651/654 and authoritative whole sentences for 652/655.
// Independent cursors let source recognition run ahead of translation.
export class Transcript {
  entries: Entry[] = []
  private source = 0
  private translation = 0
  private offset = 0
  private end = 0

  reconnect(elapsedMs: number) {
    for (let i = this.translation; i < this.entries.length; i++) {
      this.entries[i] = { ...this.entries[i], interrupted: true }
    }
    this.source = this.translation = this.entries.length
    // A quiet stretch may end well after the most recent timed caption.
    this.offset = Math.max(this.end, Math.round(elapsedMs))
  }

  append(event: CaptionEvent) {
    const side = event.name.startsWith('Source') ? 'source' : 'translation'
    const final = event.name.endsWith('Final')
    const index = this[side]
    const entry = this.entries[index] ?? {
      id: index, source: '', translation: '', sourceFinal: false, translationFinal: false,
    }
    const updated = { ...entry, [side]: final ? event.text.trim() : entry[side] + event.text }
    if (final) {
      this[side]++
      updated[side === 'source' ? 'sourceFinal' : 'translationFinal'] = true
      if (event.start_ms != null && event.end_ms != null && event.end_ms > event.start_ms) {
        updated.start_ms = this.offset + Math.max(0, event.start_ms)
        updated.end_ms = this.offset + event.end_ms
        this.end = Math.max(this.end, updated.end_ms)
      }
    }
    this.entries[index] = updated
  }
}

export function clock(ms: number, srt = false) {
  const seconds = Math.floor(ms / 1000)
  const pad = (n: number) => String(n).padStart(2, '0')
  const hours = Math.floor(seconds / 3600)
  const mmss = pad(Math.floor(seconds / 60) % 60) + ':' + pad(seconds % 60)
  return (hours || srt ? pad(hours) + ':' : '') + mmss +
    (srt ? ',' + String(ms % 1000).padStart(3, '0') : '')
}

export type Format = 'txt' | 'srt' | 'json'

export function coversAll(entries: Entry[], format: Format, bilingual: boolean) {
  return entries.every(e =>
    (!e.source || (bilingual && e.sourceFinal)) &&
    (!e.translation || e.translationFinal) &&
    (format !== 'srt' || (e.start_ms != null && e.end_ms != null)))
}

export function serialize(entries: Entry[], format: Format, bilingual: boolean) {
  const rows = entries.map(e => ({
    start_ms: e.start_ms, end_ms: e.end_ms,
    source: bilingual && e.sourceFinal ? e.source : undefined,
    translation: e.translationFinal ? e.translation : undefined,
  })).filter(row => (row.source || row.translation) &&
    (format !== 'srt' || (row.start_ms != null && row.end_ms != null)))
  if (!rows.length) return ''
  if (format === 'json') return JSON.stringify(rows, null, 2)
  return rows.map((row, i) => {
    const text = [row.source, row.translation].filter(Boolean).join('\n')
    if (format === 'txt') return text
    return [String(i + 1), clock(row.start_ms!, true) + ' --> ' + clock(row.end_ms!, true), text].join('\n')
  }).join('\n\n') + '\n'
}

const aliases: Record<string, CaptionEvent['name']> = {
  SourceSubtitleResponse: 'SourcePartial', SourceSubtitleEnd: 'SourceFinal',
  TranslationSubtitleResponse: 'TranslationPartial', TranslationSubtitleEnd: 'TranslationFinal',
}

export function parseReplay(jsonl: string): (CaptionEvent & { t_ms: number })[] {
  return jsonl.trim().split('\n').flatMap(line => {
    const e = JSON.parse(line)
    const name = aliases[e.name] ?? e.name
    return ['SourcePartial', 'SourceFinal', 'TranslationPartial', 'TranslationFinal'].includes(name)
      ? [{ ...e, name }] : []
  })
}
