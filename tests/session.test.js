const test = require('node:test')
const assert = require('node:assert/strict')
const vm = require('node:vm')
const fs = require('node:fs')

function session() {
  const fields = {}
  const calls = []
  const sent = []
  const document = {
    getElementById(id) { return fields[id] ??= { value: '', textContent: '' } },
    querySelectorAll() { return [] }
  }
  for (const [key, value] of Object.entries({
    base: 'https://example.test/v1', key: 'demo', model: 'test', count: '3', material: '公交'
  })) document.getElementById(key).value = value
  const window = {
    confirm: () => true,
    PocketModel: {
      complete(url, key, body) { sent.push({ url, key }); calls.push(JSON.parse(body)); return true },
      cancel() {}
    }
  }
  const context = vm.createContext({ window, document, URL })
  for (const name of ['logic', 'model'])
    vm.runInContext(fs.readFileSync('src/main/assets/' + name + '.js', 'utf8'), context)
  return { window, fields, calls, sent }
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

test('a key never follows the request to another server', async () => {
  const { window, fields, sent } = session()
  fields.key.dataset = { origin: 'https://other.test' }
  await fields.start.onclick()
  assert.equal(sent.length, 0)
  assert.match(fields.progress.textContent, /密钥/)
  fields.key.dataset.origin = 'https://example.test'
  const run = fields.start.onclick()
  // Editing the field during a run must not change what is sent to this address.
  fields.key.value = 'for-somewhere-else'
  for (const reply of ['roles', 'one', 'two', 'three', 'report']) {
    window.modelReply(reply, '')
    await new Promise(resolve => setImmediate(resolve))
  }
  await run
  assert.deepEqual([...new Set(sent.map(s => s.key))], ['demo'])
})

test('a local server needs no key, and output and retry notes apply', async () => {
  const { window, fields, calls, sent } = session()
  fields.base.value = 'http://192.168.1.10:11434/v1'
  fields.key.value = ''
  fields.output = { value: '2' }
  const run = fields.start.onclick()
  window.modelNote('服务商限流，5 秒后自动重试')
  assert.match(fields.progress.textContent, /自动重试/)
  assert.equal(sent[0].key, '')
  assert.equal(calls[0].max_tokens, 6000)
  assert.equal(fields.launch.disabled, true)
  assert.match(fields.launch.title, /快速推演/)
  assert.equal(fields.remove.disabled, false)
  fields.stop.onclick()
  window.modelReply('', '已停止等待。')
  await run
  assert.equal(fields.progress.textContent, '已停止')
  assert.equal(fields.launch.disabled, false)
})

test('clearing the quick session keeps the connection and the material', async () => {
  const { window, fields } = session()
  const run = fields.start.onclick()
  fields.stop.onclick()
  window.modelReply('roles', '')
  await run
  window.confirm = () => false
  fields.forget.onclick()
  assert.match(fields.stream.textContent, /roles/)
  window.confirm = () => true
  fields.forget.onclick()
  assert.equal(fields.stream.textContent, '')
  for (const id of ['base', 'model', 'key', 'material']) assert.ok(fields[id].value)
})
