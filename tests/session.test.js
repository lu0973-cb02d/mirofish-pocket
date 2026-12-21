const test = require('node:test')
const assert = require('node:assert/strict')
const vm = require('node:vm')
const fs = require('node:fs')

function session() {
  const fields = {}
  const calls = []
  const document = {
    getElementById(id) { return fields[id] ??= { value: '', textContent: '' } },
    querySelectorAll() { return Object.values(fields) }
  }
  for (const [key, value] of Object.entries({
    base: 'https://example.test/v1', key: 'demo', model: 'test', count: '3', material: '公交'
  })) document.getElementById(key).value = value
  const window = {
    confirm: () => true,
    PocketModel: { complete(url, key, body) { calls.push(JSON.parse(body)); return true } }
  }
  vm.runInNewContext(fs.readFileSync('src/main/assets/model.js', 'utf8'), { window, document, URL })
  return { window, fields, calls }
}

test('stop before next round and recover from provider error', async () => {
  const { window, fields, calls } = session()
  const first = fields.start.onclick()
  fields.stop.onclick()
  window.modelReply('roles', '')
  await first
  assert.equal(calls.length, 1)
  assert.equal(fields.progress.textContent, '已停止')
  const retry = fields.start.onclick()
  window.modelReply('', 'HTTP 429')
  await retry
  assert.match(fields.progress.textContent, /HTTP 429/)
  assert.match(fields.stream.textContent, /roles/)
  assert.equal(fields.start.disabled, false)
  assert.equal(fields.stop.hidden, true)
})

test('invalid new input preserves the previous report', async () => {
  const { window, fields } = session()
  const run = fields.start.onclick()
  fields.stop.onclick()
  window.modelReply('saved', '')
  await run
  fields.material.value = ' '
  await fields.start.onclick()
  assert.match(fields.stream.textContent, /saved/)
})

test('a failed restart restores the previous conversation for follow-up', async () => {
  const { window, fields, calls } = session()
  const run = fields.start.onclick()
  await fields.start.onclick()
  assert.equal(calls.length, 1)
  for (const reply of ['roles', 'one', 'two', 'three', 'report']) {
    window.modelReply(reply, '')
    await new Promise(resolve => setImmediate(resolve))
  }
  await run
  assert.equal(fields.progress.textContent, '已完成')
  const saved = fields.stream.textContent
  fields.material.value = 'different scenario'
  const restart = fields.start.onclick()
  window.modelReply('', 'HTTP 429')
  await restart
  assert.equal(fields.stream.textContent, saved)
  assert.equal(fields.follow.hidden, false)
  fields.question = { value: 'why?' }
  const follow = fields.send.onclick()
  const history = calls.at(-1).messages
  assert.equal(history.at(-2).content, 'report')
  assert.equal(history.at(-1).content, 'why?')
  assert.ok(history.every(message => !message.content.includes('different scenario')))
  window.modelReply('response', '')
  await follow
  assert.match(fields.stream.textContent, /response/)
})
