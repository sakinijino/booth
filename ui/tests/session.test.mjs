import test from 'node:test'
import assert from 'node:assert/strict'
import { newRun, connected, requestEnd, finished, elapsed, primaryLabel } from '../src/session.ts'

test('pause excludes idle time and resumes the same timeline, even after a reconnect', () => {
  const run = newRun()
  assert.equal(connected(run, 5), 'replace')
  requestEnd(run, 'pause', 1250)
  assert.equal(connected(run, 1251), 'ignore')
  assert.equal(finished(run, 1300), false)
  assert.equal(run.phase, 'paused')
  assert.equal(elapsed(run, 5000), 1245)
  assert.equal(connected(run, 5555), 'append')
  assert.equal(connected(run, 5666), 'append')
  assert.equal(elapsed(run, 5755), 1445)
  requestEnd(run, 'stop', 5755)
  assert.equal(finished(run, 6000), false)
  assert.equal(run.phase, 'idle')
  assert.equal(elapsed(run, 6000), 1445)
})

test('only a requested switch may restart after cleanup, and only once', () => {
  const run = newRun()
  connected(run, 0)
  requestEnd(run, 'restart', 100)
  assert.equal(finished(run, 150), true)
  assert.equal(finished(run, 151), false)
  assert.equal(connected(run, 200), 'append')
  requestEnd(run, 'restart', 300)
  assert.equal(finished(run, 305, 'service rejected'), false)
  assert.equal(run.phase, 'error')
  assert.equal(run.detail, 'service rejected')
})

test('pause during first handshake keeps the new session pending', () => {
  const run = newRun()
  run.phase = 'connecting'
  requestEnd(run, 'pause', 100)
  assert.equal(connected(run, 110), 'ignore')
  finished(run, 120)
  assert.equal(connected(run, 1000), 'replace')
  assert.equal(elapsed(run, 1200), 200)
  assert.equal(primaryLabel('paused', true, true), '继续')
  assert.equal(primaryLabel('idle', false, true), '配置翻译服务')
})
