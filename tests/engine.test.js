const test = require('node:test')
const assert = require('node:assert/strict')
const run = require('../src/main/assets/engine')
const input = '甲|100|通勤费用\n乙|-100|通勤时间'
test('simultaneous updates and graph', () => {
  const result = run(input, 1, 0)
  assert.deepEqual(result.edges, [[0, 3], [3, 0]])
  assert.deepEqual(result.history, [[100, -100], [60, -60]])
})
test('event direction, limits and determinism', () => {
  assert.equal(run(input, 1, -10).history[1][0], 50)
  assert.deepEqual(run(input, 50, 20), run(input, 50, 20))
  assert.equal(run('A|100|x\nB|100|x', 10, 20).history[1][0], 100)
})
test('invalid roles and parameters', () => {
  for (const source of ['甲|1|x', '甲|1|x\n甲|2|y', 'A||x\nB|0|x', 'A|101|x\nB|0|y'])
    assert.throws(() => run(source, 1, 0))
  assert.throws(() => run(input, 99, 0))
})
