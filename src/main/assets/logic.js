'use strict'
// Rules without a page of their own, shared by the other scripts and tested with node.

const PROVIDERS = [
  ['custom', '自定义'],
  ['openai', 'OpenAI', 'https://api.openai.com/v1'],
  ['deepseek', 'DeepSeek', 'https://api.deepseek.com/v1'],
  ['qwen', '通义千问', 'https://dashscope.aliyuncs.com/compatible-mode/v1'],
  ['kimi', 'Kimi（Moonshot）', 'https://api.moonshot.cn/v1'],
  ['zhipu', '智谱', 'https://open.bigmodel.cn/api/paas/v4'],
  ['siliconflow', '硅基流动', 'https://api.siliconflow.cn/v1'],
  ['ark', '火山方舟', 'https://ark.cn-beijing.volces.com/api/v3'],
  ['openrouter', 'OpenRouter', 'https://openrouter.ai/api/v1'],
  ['gemini', 'Gemini', 'https://generativelanguage.googleapis.com/v1beta/openai'],
  ['lan', '局域网模型', '']
]

// The app checks the resolved address again; this only explains the refusal early.
function localHost(host) {
  if (host.startsWith('[')) return host === '[::1]' || /^\[f[cd][0-9a-f]{2}:/.test(host)
  const ip = /^(\d+)\.(\d+)\.\d+\.\d+$/.exec(host)
  if (ip) {
    const a = +ip[1], b = +ip[2]
    return a === 10 || a === 127 || a === 172 && b >= 16 && b <= 31 || a === 192 && b === 168 || a === 169 && b === 254
  }
  return host === 'localhost' || host.endsWith('.local') || !host.includes('.')
}

function endpoint(base) {
  let url
  try { url = new URL(base.trim()) } catch { throw Error('请填写服务地址，例如 https://服务商域名/v1') }
  if (url.protocol === 'http:' && !localHost(url.hostname))
    throw Error('公网地址必须用 https，否则资料和密钥会被明文传输。http 只能连局域网里的模型。')
  if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password || url.search || url.hash)
    throw Error('请填写 http 或 https 地址，不能带用户名、查询参数或 #')
  const path = url.pathname.replace(/\/+$/, '') || '/v1'
  return url.origin + path + (path.endsWith('/chat/completions') ? '' : '/chat/completions')
}

function originOf(base) {
  try { return new URL(endpoint(base)).origin } catch { return '' }
}

// A key is only handed to the server it was typed or saved for.
function keyFor(field, url) {
  const owner = field.dataset && field.dataset.origin
  return owner == null || owner === new URL(url).origin ? field.value.trim() : ''
}

function readStore(storage, name) {
  try { return JSON.parse(storage.getItem(name)) || {} } catch { return {} }
}
function writeStore(storage, name, changes) {
  try { storage.setItem(name, JSON.stringify(Object.assign(readStore(storage, name), changes))) } catch {}
}

const DRAFT = ['subject', 'material', 'size', 'count', 'channels', 'startHour', 'minutes', 'forumMinutes', 'tools', 'review', 'schema']
// field(id) returns the form control. The built-in example is not a draft.
function saveDraft(storage, field, ids) {
  const changes = {}
  for (const id of ids) changes[id] = field(id).value
  if (['subject', 'material'].every(id => field(id).value === field(id).defaultValue)) changes.subject = changes.material = null
  else if (ids.includes('subject') || ids.includes('material'))
    for (const id of ['subject', 'material']) changes[id] = field(id).value
  writeStore(storage, 'draft', changes)
}
function restoreDraft(storage, field) {
  const draft = readStore(storage, 'draft')
  for (const id of DRAFT) if (typeof draft[id] === 'string') field(id).value = draft[id]
}

// What cannot be used while something is running, and why.
const busy = { job: false, quick: false, other: false }
function locks(state) {
  const result = {}
  const lock = (reason, ids) => ids.forEach(id => { result[id] = result[id] || reason })
  if (state.job) lock('后台推演进行中，结束或暂停后可用',
    ['launch', 'resume', 'interview', 'optimize', 'fork', 'remove', 'deleteReport', 'saveProfile', 'start', 'send'])
  if (state.quick) lock('快速推演进行中，结束或停止后可用', ['launch', 'resume', 'start', 'send', 'forget'])
  if (state.other) lock('正在处理上一个操作',
    ['launch', 'resume', 'interview', 'optimize', 'fork', 'remove', 'deleteReport', 'saveProfile'])
  return result
}
const LOCKABLE = ['launch', 'resume', 'interview', 'optimize', 'fork', 'remove', 'deleteReport', 'start', 'send', 'forget']
function applyLocks(document) {
  const reasons = locks(busy)
  const set = (node, reason) => { node.disabled = !!reason; node.title = reason || '' }
  LOCKABLE.forEach(id => set(document.getElementById(id), reasons[id]))
  document.querySelectorAll('.saveProfile').forEach(node => set(node, reasons.saveProfile))
  for (const [id, key] of [['homeLock', 'launch'], ['projectLock', 'resume']]) {
    const note = document.getElementById(id)
    note.textContent = reasons[key] || ''
    note.hidden = !reasons[key]
  }
}

// The page to show: the one holding a wanted row, otherwise the current one while it still exists.
function pageFor(page, total, wanted) {
  const last = Math.max(0, Math.ceil(total / 40) - 1)
  return Math.max(0, Math.min(wanted >= 0 ? Math.floor(wanted / 40) : page, last))
}

// True when a region has to be drawn again.
function changed(cache, name, parts) {
  const next = JSON.stringify(parts)
  if (cache[name] === next) return false
  cache[name] = next
  return true
}

// Rebuilds a region without closing what was open or losing what was typed, chosen, focused or scrolled.
function keepState(box, build) {
  const nodes = () => Array.from(box.querySelectorAll('[data-key]'))
  const saved = nodes().map(node => ({ key: node.dataset.key, open: node.open, value: node.value, top: node.scrollTop,
    // A "follow" list left on its newest entry should move on to the next newest.
    latest: node.dataset.follow != null && node.selectedIndex === node.options.length - 1,
    focus: !!box.ownerDocument && node === box.ownerDocument.activeElement, caret: node.selectionStart }))
  build()
  for (const old of saved) {
    const node = nodes().find(n => n.dataset.key === old.key)
    if (!node) continue
    if (old.open != null) node.open = old.open
    if (old.value != null && !old.latest && node.value !== old.value) {
      const fallback = node.value
      node.value = old.value
      if (node.value !== old.value) node.value = fallback
      else if (node.dispatchEvent) for (const type of ['input', 'change']) node.dispatchEvent(new Event(type))
    }
    if (old.top) node.scrollTop = old.top
    // A removed field drops the keyboard; give it back where the cursor was.
    if (old.focus) {
      node.focus({ preventScroll: true })
      if (old.caret != null) node.setSelectionRange(old.caret, old.caret)
    }
  }
}

const TYPES = { post: '发动态', like: '点赞', repost: '转发', quote: '引用', follow: '关注', mute: '静音', unmute: '解除静音', unfollow: '取消关注', pass: '不发言' }

function preparation(p) {
  const graph = p.advanced ? (p.ontology ? 0 : 1) + Math.ceil(p.material.length / 4000) - (p.indexed || 0) : 0
  return graph + (p.scheduledMode ? Math.ceil((p.size - (p.configured || 0)) / 8) : 0)
}

// Answers already saved for the unfinished round.
function pendingCount(p) {
  return Object.values(p.pending ? p.pending.items : {}).reduce((n, item) => n + Object.keys(item).length, 0)
}

function progressText(p, status) {
  if (status.note) return status.note
  let text = '正在提取角色关系…'
  if (p && preparation(p)) text = (p.advanced && !p.ontology ? '设计本体' :
    p.advanced && p.indexed < Math.ceil(p.material.length / 4000) ? '抽取资料关系' : '生成角色日程') + ' · 剩余 ' + preparation(p) + ' 步'
  else if (p && p.events.length >= p.size * p.rounds) text = p.plan ? '正在撰写报告…' : '正在规划报告…'
  else if (p && status.roundTotal) text = '第 ' + status.round + '/' + p.rounds + ' 轮 · 已完成 ' + status.roundDone + '/' +
    status.roundTotal + (p.split ? ' 项决策' : ' 个角色') + ' · 同时请求 ' + status.inflight + ' 个'
  else if (p) text = '正在推演…'
  if (status.pausing) return text + ' · 当前请求结束后暂停'
  return status.roundPause ? text + ' · 本轮结束后暂停' : text
}

function idleText(p) {
  if (p.report) return '推演完成 · 已保存'
  const why = { system: '系统时限到了，打开 App 后点继续',
    round: '本轮结束后已暂停，' + (p.events.length < p.size * p.rounds ? '可以加入新事件再继续' : '继续后写报告'),
    review: '角色和日程已生成，确认后点继续', error: '出错后已停下 · 可继续' }[p.pausedBy]
  if (why) return why
  if (preparation(p)) return '准备中 · 还需 ' + preparation(p) + ' 步'
  return p.pending ? '本轮已保存 ' + pendingCount(p) + ' 项回答 · 继续时补齐其余' : '已保存进度 · 可继续'
}

const STATES = { preparing: '准备中', running: '推演中', paused: '已暂停', failed: '出错停下', done: '已完成' }
function listLine(item) {
  return (STATES[item.state] || '') + ' · ' + item.done + '/' + item.rounds + ' 轮' +
    (item.updated ? ' · ' + new Date(item.updated).toLocaleString() : '')
}

// Empty when the project already uses the current connection.
function switchQuestion(p, settings) {
  if (p.url === settings.url && p.model === settings.model) return ''
  const name = (model, url) => model + (p.url === settings.url ? '' : '（' + new URL(url).host + '）')
  const next = name(settings.model, settings.url)
  return '这个项目之前用的是 ' + name(p.model, p.url) + '，现在是 ' + next + '，要换成 ' + next + ' 继续吗？之后的步骤会用 ' + next + '。'
}

function basisNote(p) {
  const s = p.sampling
  const parts = [s ? '共 ' + s.total + ' 条公开记录，规划提纲时参考了其中 ' + s.used + ' 条' : '当前共 ' + p.events.length + ' 条记录']
  const switches = (p.modelLog || []).slice(1).filter(e => e.from > 0 || e.sections > 0).length
  if (switches) parts.push('中途换过 ' + switches + ' 次模型，没有标明模型的内容出自最初的 ' + p.modelLog[0].model)
  const fixed = p.events.filter(e => e.fixed).length
  if (fixed) parts.push(fixed + ' 条记录的模型回答经过自动修正')
  return '依据说明：' + parts.join('；') + '。'
}

const by = item => item.model ? '（模型 ' + item.model + '）' : ''
// The sections written so far.
const sectionsText = p => (p.sections || []).map(s => s.title + by(s) + '\n\n' + s.text).join('\n\n')

// What was typed for this project but never sent, given what the project already holds.
function unsent(typed, p) {
  const has = { query: p.interviews.map(t => t.question), news: p.news.map(n => n.text) }
  const keep = id => typed.id === p.id && typed[id] && !has[id].includes(typed[id]) ? typed[id] : ''
  return { query: keep('query'), news: keep('news') }
}

function projectMarkdown(p) {
  const name = i => i === -1 ? '报告分析师' : p.actors[i].name
  const sections = p.sections || []
  const lines = ['# ' + p.title]
  if (!p.report) lines.push('> 报告还没写完。当前进度：已完成 ' + Math.floor(p.events.length / p.size) + '/' + p.rounds +
    ' 轮，' + p.events.length + ' 条记录，报告写了 ' + sections.length + ' 节。')
  const report = p.report || sectionsText(p)
  if (report) lines.push('## 报告', report)
  lines.push('## 角色关系')
  p.actors.forEach(a => lines.push(a.name + ' · ' + a.goal + (a.target ? ' · ' + a.relation + ' → ' + a.target : '')))
  if (p.trace && p.trace.length) {
    lines.push('## 报告补查')
    for (const item of p.trace) {
      const sources = item.results.map(row => item.tool === '记录' ? '#' + row['编号'] :
        row.from ? row.from + ' → ' + row.relation + ' → ' + row.to : JSON.stringify(row))
      lines.push('第 ' + item.section + ' 节 · ' + item.tool + '「' + item.query + '」 · ' + (sources.join('、') || '无匹配'))
    }
  }
  lines.push('## 关系证据')
  ;(p.graph || []).forEach(f => lines.push(f.origin + ' · ' + f.from + ' → ' + (TYPES[f.relation] || f.relation) +
    ' → ' + f.to + (f.quote ? ' · ' + f.quote : '') + (f.record ? ' · #' + f.record : '')))
  lines.push('## 行动记录')
  p.news.forEach(n => lines.push('第 ' + n.round + ' 轮新增事件：' + n.text))
  p.events.forEach((e, i) => !(e.microIdle && e.forumIdle) && lines.push('#' + (i + 1) + ' 第 ' + e.round + ' 轮 · ' + name(e.actor) +
    (e.model ? ' · 模型 ' + e.model : '') + '\n\n' + e.action + '\n\n论坛' + (e.reply ? '回复 #' + e.reply : '发帖') + '：' + e.forum))
  p.interviews.forEach(t => lines.push('## ' + name(t.actor) + ' · ' + t.question + by(t), t.answer))
  if (!report.includes('依据说明')) lines.push(basisNote(p))
  return lines.join('\n\n')
}

if (typeof module !== 'undefined') module.exports = { PROVIDERS, localHost, endpoint, originOf, keyFor, readStore, writeStore,
  DRAFT, saveDraft, restoreDraft, busy, locks, applyLocks, pageFor, changed, keepState, preparation, pendingCount, progressText,
  idleText, listLine, switchQuestion, basisNote, sectionsText, unsent, projectMarkdown }
