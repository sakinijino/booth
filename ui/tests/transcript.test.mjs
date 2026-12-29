import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { Transcript, serialize, parseReplay, clock, coversAll } from '../src/transcript.ts'

const fixture = readFileSync(new URL('../../testdata/replay/harvard_en_zh_s2s.jsonl', import.meta.url), 'utf8')
const events = parseReplay(fixture)

test('real AST deltas accumulate, final text replaces and pairs once', () => {
  const t = new Transcript()
  for (const event of events.slice(0, 3)) t.append(event)
  assert.equal(t.entries[0].source, 'The birch')
  for (const event of events.slice(3)) t.append(event)
  assert.equal(t.entries.length, 10)
  assert.ok(t.entries.every(e => e.sourceFinal && e.translationFinal))
  assert.equal(t.entries[0].translation, '桦木独木舟在光滑的木板上滑动。')
  assert.equal(t.entries.at(-1).end_ms, 32132)
  const srt = serialize(t.entries, 'srt', true)
  assert.match(srt, /^1\n00:00:00,432 --> 00:00:03,152\nThe birch canoe slid on the smooth planks\.\n桦木/)
  assert.match(srt, /\n10\n00:00:30,052 --> 00:00:32,132/)
  assert.equal(JSON.parse(serialize(t.entries, 'json', false))[0].source, undefined)
  assert.ok(!serialize(t.entries, 'txt', false).includes('The birch'))
})

test('independent source and translation progress, incomplete deltas stay out of export', () => {
  const t = new Transcript()
  t.append({ name: 'SourceFinal', text: 'A' })
  t.append({ name: 'SourceFinal', text: 'B' })
  t.append({ name: 'TranslationPartial', text: '旧' })
  assert.equal(serialize(t.entries, 'txt', false), '')
  t.append({ name: 'TranslationFinal', text: '甲' })
  t.append({ name: 'TranslationFinal', text: '乙' })
  assert.equal(serialize(t.entries, 'txt', true), 'A\n甲\n\nB\n乙\n')
  assert.equal(serialize(t.entries, 'srt', true), '')
})

test('reconnect seals incomplete pairs and keeps the export timeline increasing', () => {
  const t = new Transcript()
  const first = { name: 'SourceFinal', text: 'A', start_ms: 0, end_ms: 1000 }
  t.append(first)
  t.reconnect(800)
  t.append({ ...first, name: 'TranslationFinal', text: '乙' })
  assert.equal(t.entries[1].start_ms, 1000)
  assert.equal(t.entries[0].translation, '')
  assert.equal(t.entries[0].interrupted, true)
  assert.equal(t.entries[1].interrupted, undefined)
  assert.equal(clock(3600123, true), '01:00:00,123')
})

test('reconnecting after silence preserves the gap without fractional SRT timestamps', () => {
  const t = new Transcript()
  t.append({ name: 'SourceFinal', text: 'A', start_ms: 0, end_ms: 15000 })
  t.reconnect(60000.1)
  t.append({ name: 'TranslationFinal', text: '乙', start_ms: 1000, end_ms: 2000 })
  assert.match(serialize(t.entries, 'srt', true), /00:01:01,000 --> 00:01:02,000/)
})

test('partial or filtered exports cannot dismiss the overwrite warning', () => {
  const t = new Transcript()
  t.append({ name: 'SourceFinal', text: 'Source' })
  t.append({ name: 'TranslationFinal', text: '译文' })
  assert.equal(coversAll(t.entries, 'txt', true), true)
  assert.equal(coversAll(t.entries, 'txt', false), false)
  assert.equal(coversAll(t.entries, 'srt', true), false)
  t.append({ name: 'SourcePartial', text: 'unfin' })
  assert.equal(coversAll(t.entries, 'json', true), false)
})
