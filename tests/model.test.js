const test = require('node:test')
const assert = require('node:assert/strict')
const { endpoint } = require('../src/main/assets/logic')
const { simulateWithModel } = require('../src/main/assets/model')
test('HTTPS and suffix handling', () => {
  for (const s of ['', '/v1/', '/v1/chat/completions'])
    assert.equal(endpoint('https://model.example' + s), 'https://model.example/v1/chat/completions')
  for (const url of ['http://model.example', 'https://key@model.example', 'https://a.example/?token=1', 'ftp://192.168.1.2', ''])
    assert.throws(() => endpoint(url))
})
test('model simulation orders requests and stops on error', async () => {
  const calls = []
  await simulateWithModel('案例', 3, p => calls.push(p))
  assert.equal(calls.length, 5)
  assert.match(calls[0], /案例/)
  assert.match(calls[4], /总结报告/)
  let n = 0
  await assert.rejects(simulateWithModel('案例', 3, async () => { n++; throw Error('offline') }))
  assert.equal(n, 1)
})
