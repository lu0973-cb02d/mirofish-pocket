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
