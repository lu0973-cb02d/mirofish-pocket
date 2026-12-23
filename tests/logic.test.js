const test = require('node:test')
const assert = require('node:assert/strict')
const logic = require('../src/main/assets/logic')

function storage() {
  const data = {}
  return { data, getItem: k => data[k] ?? null, setItem: (k, v) => { data[k] = String(v) } }
}
function form(values) {
  const fields = {}
  const field = id => fields[id] ??= { value: values[id] ?? '', defaultValue: values[id] ?? '' }
  logic.DRAFT.forEach(field)
  return field
}

test('drafts come back after reopening, the built-in example does not count', () => {
  const store = storage(), defaults = { subject: '示例', material: '示例资料', count: '3' }
  const first = form(defaults)
  first('count').value = '24'
  logic.saveDraft(store, first, ['count'])
  let next = form(defaults)
  logic.restoreDraft(store, next)
  assert.equal(next('count').value, '24')
  assert.equal(next('material').value, '示例资料')
  first('material').value = '我的资料'
  logic.saveDraft(store, first, ['material'])
  next = form(defaults)
  logic.restoreDraft(store, next)
  assert.deepEqual([next('subject').value, next('material').value], ['示例', '我的资料'])
  first('material').value = '示例资料'
  logic.saveDraft(store, first, ['material'])
  next = form(defaults)
  logic.restoreDraft(store, next)
  assert.equal(next('material').value, '示例资料')
  assert.equal(next('count').value, '24')
  assert.doesNotThrow(() => logic.restoreDraft({ getItem: () => '{broken' }, next))
})

test('a key is only handed to the server it belongs to', () => {
  const field = { value: ' secret ', dataset: { origin: logic.originOf('https://a.example/v1') } }
  assert.equal(logic.keyFor(field, logic.endpoint('https://a.example/other')), 'secret')
  for (const base of ['https://b.example/v1', 'https://a.example:8443/v1', 'http://localhost/v1'])
    assert.equal(logic.keyFor(field, logic.endpoint(base)), '')
})

test('http is accepted for the local network only', () => {
  for (const host of ['localhost', '127.0.0.1', '10.1.2.3', '172.16.0.1', '172.31.9.9', '192.168.1.5', '169.254.1.1',
    'nas', 'box.local', '[::1]', '[fc00::1]', '[fd12:3456::1]'])
    assert.equal(logic.endpoint('http://' + host + ':11434/v1'), 'http://' + host + ':11434/v1/chat/completions')
  for (const host of ['8.8.8.8', '172.32.0.1', '192.169.0.1', 'api.example.com', '[2001:db8::1]', '[fd::1]', '134744072'])
    assert.throws(() => logic.endpoint('http://' + host + '/v1'), /https/, host)
})

test('every preset builds a chat completions address', () => {
  for (const [id, , base] of logic.PROVIDERS) if (base) assert.equal(logic.endpoint(base), base + '/chat/completions', id)
})

const project = extra => Object.assign({ size: 16, rounds: 72, events: [], news: [], split: false }, extra)

test('progress text', () => {
  const status = { note: '', round: 3, roundDone: 5, roundTotal: 16, inflight: 3 }
  assert.equal(logic.progressText(project(), status), '第 3/72 轮 · 已完成 5/16 个角色 · 同时请求 3 个')
  assert.match(logic.progressText(project(), { ...status, roundPause: true }), /本轮结束后暂停$/)
  assert.match(logic.progressText(project(), { ...status, pausing: true }), /当前请求结束后暂停$/)
  assert.equal(logic.progressText(project(), { ...status, note: '服务商限流，5 秒后自动重试' }), '服务商限流，5 秒后自动重试')
  assert.equal(logic.progressText(null, {}), '正在提取角色关系…')
  assert.equal(logic.pendingCount(project({ pending: { round: 1, items: { 0: { micro: {}, forum: {} }, 1: { micro: {} } } } })), 3)
  assert.match(logic.idleText(project({ pausedBy: 'system' })), /系统时限到了/)
  assert.match(logic.idleText(project({ pausedBy: 'round' })), /可以加入新事件再继续$/)
  assert.match(logic.idleText(project({ pausedBy: 'round', size: 1, rounds: 1, events: [{}] })), /继续后写报告$/)
  assert.match(logic.idleText(project({ pending: { items: { 0: { both: {} } } } })), /已保存 1 项/)
})

test('a redraw keeps open sections, typed text and choices', () => {
  let nodes = []
  const box = { querySelectorAll: () => nodes }
  const node = (key, extra) => Object.assign({ dataset: { key }, scrollTop: 0 }, extra)
  const at = (value, count) => node('at', { dataset: { key: 'at', follow: '' }, value, selectedIndex: +value, options: { length: count } })
  nodes = [node('memory', { open: true }), node('find', { value: '夜班' }), node('list', { scrollTop: 40 }), at('1', 2)]
  logic.keepState(box, () => {
    nodes = [node('memory', { open: false }), node('find', { value: '' }), node('list'), at('2', 3)]
  })
  assert.equal(nodes[0].open, true)
  assert.equal(nodes[1].value, '夜班')
  assert.equal(nodes[2].scrollTop, 40)
  assert.equal(nodes[3].value, '2', 'a list left on the latest round follows the next one')
  nodes[3] = at('0', 3)
  logic.keepState(box, () => { nodes = [at('3', 4)] })
  assert.equal(nodes[0].value, '0')
})

test('a redraw keeps the field being typed in focused', () => {
  const calls = []
  const field = () => ({ dataset: { key: 'find' }, value: '夜班', selectionStart: 1,
    focus: () => calls.push('focus'), setSelectionRange: at => calls.push(at) })
  let nodes = [field()]
  const box = { querySelectorAll: () => nodes, ownerDocument: { activeElement: nodes[0] } }
  logic.keepState(box, () => { nodes = [field()] })
  assert.deepEqual(calls, ['focus', 1])
})

test('the record page survives new records, and unchanged regions are not redrawn', () => {
  assert.equal(logic.pageFor(2, 130, -1), 2)
  assert.equal(logic.pageFor(2, 190, -1), 2)
  assert.equal(logic.pageFor(3, 41, -1), 1)
  assert.equal(logic.pageFor(3, 0, -1), 0)
  assert.equal(logic.pageFor(0, 130, 85), 2)
  const cache = {}
  assert.equal(logic.changed(cache, 'feed', [16]), true)
  assert.equal(logic.changed(cache, 'feed', [16]), false)
  assert.equal(logic.changed(cache, 'feed', [32]), true)
})

test('only conflicting controls are locked, each with a reason', () => {
  const idle = logic.locks({})
  assert.deepEqual(idle, {})
  const job = logic.locks({ job: true })
  for (const id of ['resume', 'launch', 'remove', 'saveProfile', 'fork', 'interview', 'start']) assert.match(job[id], /推演进行中/, id)
  for (const id of ['export', 'copy', 'share', 'connect', 'notifications', 'back', 'forget']) assert.equal(job[id], undefined, id)
  const quick = logic.locks({ quick: true })
  assert.match(quick.launch, /快速推演/)
  assert.equal(quick.remove, undefined)
})

test('switching models is confirmed by name, only when something differs', () => {
  const saved = { url: 'https://a.example/v1/chat/completions', model: 'A' }
  assert.equal(logic.switchQuestion(saved, { ...saved }), '')
  assert.equal(logic.switchQuestion(saved, { url: saved.url, model: 'B' }),
    '这个项目之前用的是 A，现在是 B，要换成 B 继续吗？之后的步骤会用 B。')
  assert.match(logic.switchQuestion(saved, { url: 'https://b.example/v1/chat/completions', model: 'A' }), /a\.example.*b\.example/)
})

test('an unfinished project exports what exists and says how far it got', () => {
  const data = {
    title: '公交', size: 2, rounds: 3, news: [], interviews: [], graph: [],
    actors: [{ name: '甲', goal: '省钱' }, { name: '乙', goal: '安静' }],
    events: [{ actor: 0, round: 1, action: '动态', forum: '帖子', fixed: ['截短'] }, { actor: 1, round: 1, action: 'a', forum: 'b' }]
  }
  const text = logic.projectMarkdown(data)
  assert.match(text, /报告还没写完。当前进度：已完成 1\/3 轮，2 条记录/)
  assert.match(text, /依据说明：当前共 2 条记录；1 条记录的模型回答经过自动修正。$/)
  const switched = logic.projectMarkdown({ ...data, modelLog: [{ from: 0, model: 'm' }, { from: 2, model: 'n' }],
    sections: [{ title: '转折', text: '正文一' }, { title: '传播', text: '正文二', model: 'n' }],
    events: [data.events[0], { ...data.events[1], model: 'n' }],
    interviews: [{ actor: 0, question: '为什么', answer: '因为', model: 'n' }] })
  assert.match(switched, /#1 第 \d+ 轮 · [^\n]*[^n]\n\n[^]*#2 第 \d+ 轮 · [^\n]* · 模型 n\n/)
  assert.match(switched, /为什么（模型 n）\n\n因为/)
  assert.match(switched, /## 报告\n\n转折\n\n正文一\n\n传播（模型 n）\n\n正文二\n\n/)
  assert.match(switched, /中途换过 1 次模型，没有标明模型的内容出自最初的 m/)
  const done = logic.projectMarkdown({ ...data, report: '结论\n\n依据说明：已写。', sampling: { total: 2, used: 2 } })
  assert.equal(done.split('依据说明').length, 2)
  assert.doesNotMatch(done, /还没写完/)
})

test('what was typed but not sent comes back for the same project only', () => {
  const p = { id: 7, interviews: [{ question: '问过的' }], news: [{ text: '用过的' }] }
  assert.deepEqual(logic.unsent({ id: 7, query: '没问的', news: '没用的' }, p), { query: '没问的', news: '没用的' })
  assert.deepEqual(logic.unsent({ id: 7, query: '问过的', news: '用过的' }, p), { query: '', news: '' })
  assert.deepEqual(logic.unsent({ id: 8, query: '没问的', news: '没用的' }, p), { query: '', news: '' })
  assert.deepEqual(logic.unsent({}, p), { query: '', news: '' })
})
