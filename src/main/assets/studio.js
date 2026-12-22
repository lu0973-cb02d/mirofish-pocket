'use strict'
;(() => {
  const $ = id => document.getElementById(id)
  const value = id => $(id).value.trim()
  const hidden = (id, state) => { $(id).hidden = state }
  const setText = (id, text) => { $(id).textContent = text }
  const tabs = ['home', 'projects', 'settings', 'workspace']
  const modes = ['deep', 'quick', 'local']
  const views = ['graph', 'feed', 'analysis', 'chat']
  let project, pending, running, timer
  let mode = 'deep', tab = 'home', lastTab = 'home', view = 'graph'
  function add(parent, tag, content) {
    const node = document.createElement(tag)
    if (content != null) node.textContent = content
    parent.appendChild(node)
    return node
  }
  function notice(message) {
    clearTimeout(timer)
    setText('notice', message)
    hidden('notice', !message)
    timer = setTimeout(() => hidden('notice', true), 6000)
  }
  $('notice').onclick = () => notice('')
  function native(action, args, key) {
    return new Promise((resolve, reject) => {
      if (!window.PocketStudio) return reject(Error('请在 Android 应用中打开本机工作台'))
      if (pending) return reject(Error('正在处理上次操作'))
      pending = { resolve, reject }
      if (!window.PocketStudio.dispatch(JSON.stringify(Object.assign({ action }, args)), key || '')) {
        pending = null
        reject(Error('本机任务仍在执行'))
      }
    })
  }
  window.studioReply = result => {
    const job = pending
    pending = null
    if (job) result.error ? job.reject(Error(result.error)) : job.resolve(result)
  }
  function go(next) {
    if (next === 'settings' && tab !== 'settings') lastTab = tab
    tab = next
    tabs.forEach(t => hidden(t, t !== tab))
    document.querySelectorAll('[data-tab]').forEach(btn =>
      btn.classList.toggle('active', btn.dataset.tab === (tab === 'workspace' ? 'projects' : tab)))
    window.scrollTo(0, 0)
    if (tab === 'projects') library()
  }
  document.querySelectorAll('[data-tab]').forEach(btn => { btn.onclick = () => go(btn.dataset.tab) })
  window.pocketBack = () => {
    if (running || !$('stop').hidden) { notice('请先暂停当前任务'); return true }
    if (tab === 'home') return false
    go(tab === 'workspace' ? 'projects' : tab === 'settings' ? lastTab : 'home')
    return true
  }
  $('back').onclick = () => go('projects')
  $('connect').onclick = () => go('settings')
  $('disconnect').onclick = () => {
    for (const id of ['base', 'model', 'key']) $(id).value = ''
    connected()
    notice('已清除本次连接')
  }
  function connected() {
    const ready = Boolean(value('base') && value('model') && value('key'))
    $('connect').classList.toggle('ready', ready)
    setText('connection', ready ? '已配置' : '连接模型')
  }
  for (const id of ['base', 'model', 'key']) $(id).addEventListener('input', connected)
  function config() {
    let url
    try { url = endpoint(value('base')) } catch (e) { throw Error('请填写有效的 HTTPS 模型地址') }
    if (!value('model') || !value('key')) throw Error('请填写模型 ID 和 API Key')
    return { url, model: value('model') }
  }
  $('apply').onclick = () => {
    try { config(); notice(''); connected(); go(lastTab) } catch (e) { notice(e.message) }
  }
  function switchMode(next) {
    mode = next
    modes.forEach(m => $(m).classList.toggle('active', m === mode))
    hidden('scenario', mode === 'local')
    hidden('lab', mode !== 'local')
    for (const option of $('count').options) {
      option.disabled = mode !== 'deep' && ![1, 3, 5].includes(+option.value)
    }
    if (mode !== 'deep' && ![1, 3, 5].includes(+value('count'))) $('count').value = '3'
    hidden('channelsLabel', mode !== 'deep')
    hidden('toolsLabel', mode !== 'deep')
    hidden('sizeLabel', mode !== 'deep')
    hidden('launch', mode !== 'deep')
    hidden('start', mode !== 'quick')
    hidden('quickResults', mode !== 'quick')
    updateCost()
  }
  function updateCost() {
    const deep = mode === 'deep'
    const calls = (deep ? 5 + 2 * Number(value('tools')) : 2) + Number(value('count')) * (deep ? Number(value('size')) * Number(value('channels')) : 1)
    setText('cost', '最多 ' + calls + ' 次模型调用 · ' + (deep ? '逐角色决策，自动存档' : '共享对话，关闭后不保存'))
  }
  modes.forEach(m => { $(m).onclick = () => switchMode(m) })
  $('channels').onchange = $('tools').onchange = $('size').onchange = $('count').onchange = updateCost
  function lengthLabel() {
    setText('length', $('material').value.length + ' / 10000')
    setText('example', value('material') === $('material').defaultValue ? '清空示例' : '恢复示例')
  }
  $('material').oninput = lengthLabel
  $('example').onclick = () => {
    const clear = value('material') === $('material').defaultValue
    if (!clear && (value('material') || value('subject')) && !confirm('覆盖当前资料和标题？')) return
    for (const id of ['subject', 'material']) $(id).value = clear ? '' : $(id).defaultValue
    lengthLabel()
  }
  $('import').onclick = () => window.PocketFiles.pick()
  window.documentReply = (text, message) => {
    if (text) {
      const existing = value('material') === $('material').defaultValue ? '' : value('material')
      const combined = existing ? existing + '\n\n' + text : text
      if (combined.length > 10000) return notice('合并后超过一万字，请精简后重试')
      if (!existing) $('subject').value = text.split('\n')[0].slice(0, 28)
      $('material').value = combined
      lengthLabel()
    }
    notice(message)
  }
  async function library() {
    const list = $('library')
    list.textContent = '正在读取…'
    try {
      const { items } = await native('list')
      list.textContent = items.length ? '' : '还没有项目。回到工作台开始多角色推演。'
      for (const item of items) {
        const btn = add(list, 'button', item.title)
        btn.className = 'project'
        add(btn, 'small', '项目 #' + item.id + '　查看与继续 →')
        btn.onclick = async () => {
          try {
            project = await native('open', { id: item.id })
            if (tab === 'projects') openProject()
          } catch (e) { notice(e.message) }
        }
      }
    } catch (e) { list.textContent = e.message }
  }
  function showView(next) {
    view = next
    views.forEach(t => hidden(t, t !== next))
    document.querySelectorAll('[data-view]').forEach(btn => btn.classList.toggle('active', btn.dataset.view === view))
  }
  document.querySelectorAll('[data-view]').forEach(btn => { btn.onclick = () => showView(btn.dataset.view) })
  function evidence(p, panel) {
    const card = add(panel, 'section')
    add(card, 'h2', '关系证据')
    const entities = new Map(p.actors.map(a => [a.name, a.kind]))
    for (const f of p.graph) {
      if (!entities.has(f.from)) entities.set(f.from, f.fromKind || '资料实体')
      if (!entities.has(f.to)) entities.set(f.to, f.toKind || '资料实体')
    }
    const typesMenu = add(card, 'select')
    typesMenu.id = 'entityType'
    typesMenu.setAttribute('aria-label', '按类型查看实体')
    typesMenu.add(new Option('所有类型', ''))
    for (const kind of new Set(entities.values())) typesMenu.add(new Option(kind, kind))
    const entity = add(card, 'select')
    entity.id = 'entityName'
    entity.setAttribute('aria-label', '选择实体')
    const summary = add(card, 'p')
    summary.className = 'hint'
    const input = add(card, 'input')
    input.placeholder = '查找实体、关系或原文'
    input.type = 'search'
    const round = add(card, 'select')
    round.setAttribute('aria-label', '图谱时间线')
    round.add(new Option('全部轮次', -1))
    round.add(new Option('初始资料与假设', 0))
    for (let n = 1; n <= Math.floor(p.events.length / p.size); n++) round.add(new Option('第 ' + n + ' 轮行动', n))
    const list = add(card, 'div')
    list.id = 'facts'
    const draw = () => {
      list.textContent = ''
      let incoming = 0, outgoing = 0
      const accepted = new Set()
      entities.forEach((kind, name) => {
        if ((!typesMenu.value || kind === typesMenu.value) && (!entity.value || name === entity.value)) accepted.add(name)
      })
      for (const f of p.graph) {
        if (f.round > +$('historyAt').value) continue
        if (!accepted.has(f.from) && !accepted.has(f.to)) continue
        if (+round.value !== -1 && f.round !== +round.value) continue
        const rel = f.origin === '模拟行动' ? (types[f.relation] || f.relation) : f.relation
        const line = f.from + ' → ' + rel + ' → ' + f.to
        if (!(line + (f.quote || '')).toLowerCase().includes(input.value.trim().toLowerCase())) continue
        if (accepted.has(f.from)) outgoing++
        if (accepted.has(f.to)) incoming++
        const row = add(list, 'div')
        add(row, 'p', line)
        add(row, 'small', f.origin + (f.record ? ' · 第 ' + f.round + ' 轮 #' + f.record + ' → #' + f.target : ''))
        if (f.quote) add(row, 'p', '「' + f.quote + '」').className = 'hint'
      }
      summary.textContent = accepted.size + ' 个实体 · ' + list.children.length + ' 条关系 · 发出 ' + outgoing + ' · 指向 ' + incoming
      if (!list.children.length) list.textContent = '没有匹配的关系'
    }
    typesMenu.onchange = () => {
      entity.options.length = 0
      entity.add(new Option('所有实体', ''))
      entities.forEach((kind, name) => {
        if (!typesMenu.value || kind === typesMenu.value) entity.add(new Option(name, name))
      })
      draw()
    }
    input.oninput = entity.onchange = round.onchange = draw
    $('historyAt').addEventListener('change', () => {
      if (+round.value > +$('historyAt').value) round.value = '-1'
      draw()
    })
    typesMenu.onchange()
  }
  function graph(p) {
    const panel = $('graph')
    panel.textContent = ''
    const card = add(panel, 'section')
    const svg = (tag, attrs, parent) => {
      const node = document.createElementNS('http://www.w3.org/2000/svg', tag)
      Object.keys(attrs).forEach(k => node.setAttribute(k, attrs[k]))
      parent.appendChild(node)
      return node
    }
    if (p.selection) add(card, 'small', p.selection)
    const timeLabel = add(card, 'label', '关系与记忆回放')
    const at = add(timeLabel, 'select')
    at.id = 'historyAt'
    at.add(new Option('初始关系', 0))
    const completed = Math.floor(p.events.length / p.size)
    for (let i = 1; i <= completed; i++) at.add(new Option('第 ' + i + ' 轮结束时', i))
    at.value = completed
    const canvas = svg('svg', { viewBox: '0 0 320 280', role: 'img', 'aria-label': '角色关系网络' }, card)
    const points = p.actors.map((a, i) => {
      const angle = i * 2 * Math.PI / p.size
      return { x: 160 + Math.sin(angle) * 107, y: 130 - Math.cos(angle) * 96 }
    })
    const links = svg('g', {}, canvas)
    points.forEach((a, i) => {
      const b = points[p.actors.findIndex(other => other.name === p.actors[i].target)]
      if (!b) return
      svg('line', { x1: a.x, y1: a.y, x2: b.x, y2: b.y, stroke: '#bdd7d3', 'stroke-width': 2 }, canvas)
    })
    points.forEach((a, i) => {
      svg('circle', { cx: a.x, cy: a.y, r: 17, fill: ['#b0f2dc', '#ffd2a0', '#a9dbf6'][i % 3] }, canvas)
      svg('text', { x: a.x, y: a.y + 4, 'text-anchor': 'middle' }, canvas).textContent = i + 1
      svg('text', { x: a.x, y: a.y + 34, 'text-anchor': 'middle' }, canvas).textContent = [...p.actors[i].name].slice(0, 6).join('')
    })
    const status = add(card, 'div')
    status.id = 'connections'
    const activity = add(panel, 'div')
    const redraw = () => {
      links.textContent = status.textContent = activity.textContent = ''
      const byPair = new Map()
      const events = p.events.filter(e => e.round <= +at.value)
      events.forEach((e, index) => {
        if (!e.ref) return
        const other = p.events[e.ref - 1].actor
        const id = e.actor + '/' + other
        if (['follow', 'mute'].includes(e.type)) byPair.set(id, { e, other, index })
        if (['unfollow', 'unmute'].includes(e.type)) byPair.delete(id)
      })
      add(status, 'small', '浅色为初始关系 · 绿色为关注 · 橙色为静音')
      byPair.forEach(({ e, other, index }) => {
        const a = points[e.actor], b = points[other]
        svg('line', { x1: a.x, y1: a.y, x2: b.x, y2: b.y, stroke: e.type === 'mute' ? '#d47820' : '#008378', 'stroke-width': 4 }, links)
        add(status, 'p', person(p, e.actor) + ' → ' + types[e.type] + ' → ' + person(p, other) + ' · #' + (index + 1))
      })
      if (!byPair.size) add(status, 'p', '本轮暂无生效的关注或静音')
      actorCards(p, activity, events)
    }
    at.onchange = redraw
    redraw()
    evidence(p, panel)
    panel.appendChild(activity)
  }
  function actorCards(p, panel, events) {
    p.actors.forEach((actor, i) => {
      const entry = add(panel, 'section')
      add(entry, 'strong', (i + 1) + '　' + actor.name + ' · ' + actor.kind)
      add(entry, 'p', actor.source ? '资料摘录 · ' + actor.source : '无直接引文 · 模型假设').className = 'hint'
      add(entry, 'p', (actor.edited ? '手动设定 · ' : '') + actor.goal)
      if (!running && !p.draft && !p.events.length) {
        const editor = add(entry, 'details')
        add(editor, 'summary', '修改角色类型与目标')
        const kind = add(add(editor, 'label', '实体类型'), 'input')
        kind.value = actor.kind
        kind.maxLength = 12
        const goal = add(add(editor, 'label', '背景和目标'), 'textarea')
        goal.value = actor.goal
        goal.maxLength = 120
        const save = add(editor, 'button', '保存角色')
        save.className = 'secondary saveProfile'
        save.onclick = async () => {
          if (running || !goal.value.trim() || !kind.value.trim()) return notice('请填写类型和目标')
          lock(true)
          try {
            project = await native('profile', { id: p.id, actor: i, goal: goal.value, kind: kind.value })
            notice('角色已保存')
          } catch (e) { notice(e.message) }
          finally { unlock() }
        }
      }
      add(entry, 'small', actor.target ? actor.relation + ' → ' + actor.target : '暂无明确的对外关系')
      const notes = events.filter(e => e.actor === i)
      const received = events.filter(e => e.reply && p.events[e.reply - 1].actor === i)
      add(entry, 'p', '发起回复 ' + notes.filter(e => e.reply).length + ' · 收到回复 ' + received.length +
        ' · 收到转发或引用 ' + events.filter(e => ['quote', 'repost'].includes(e.type) && p.events[e.ref - 1].actor === i).length).className = 'hint'
      if (notes.length) {
        const detail = add(entry, 'details')
        add(detail, 'summary', '角色记忆 · ' + notes.length)
        const search = add(detail, 'input')
        search.placeholder = '查找该角色的备忘'
        const list = add(detail, 'div')
        const draw = () => {
          list.textContent = ''
          notes.filter(e => e.memory.toLowerCase().includes(search.value.trim().toLowerCase())).forEach(e => {
            add(list, 'p', '#' + (p.events.indexOf(e) + 1) + ' · 第 ' + e.round + ' 轮　' + e.memory)
            if (e.recalled && e.recalled.length) add(list, 'small', (p.split ? '短动态' : '决策') + '前提供的记忆 #' + e.recalled.join('、#'))
            if (e.forumRecalled && e.forumRecalled.length) add(list, 'small', '论坛决策前提供的记忆 #' + e.forumRecalled.join('、#'))
          })
          if (!list.children.length) list.textContent = '没有匹配的备忘'
        }
        search.oninput = draw
        draw()
      }
    })
  }
  const types = { post: '发动态', like: '点赞', repost: '转发', quote: '引用', follow: '关注', mute: '静音', unmute: '解除静音', unfollow: '取消关注', pass: '不发言' }
  function timeline() {
    const p = project
    const list = $('events')
    list.textContent = ''
    const q = value('search').toLowerCase()
    const order = p.events.map((e, i) => ({ e, i, hits: 0 }))
    p.events.forEach(e => {
      if (e.ref && ['like', 'repost', 'quote'].includes(e.type)) order[e.ref - 1].hits++
      if (e.reply) order[e.reply - 1].hits++
    })
    if (value('order') === 'score') order.sort((a, b) => b.hits - a.hits)
    order.forEach(({ e, i, hits }) => {
      const name = p.actors[e.actor].name
      if (!(e.action + e.forum + name).toLowerCase().includes(q)) return
      const card = add(list, 'section')
      card.id = 'record-' + (i + 1)
      add(card, 'strong', '#' + (i + 1) + '　' + name)
      add(card, 'p', '第 ' + e.round + ' 轮 · ' + hits + ' 次互动').className = 'hint'
      if (value('platform') !== 'forum') {
        add(card, 'small', '短动态 · ' + types[e.type] + (e.ref ? ' #' + e.ref : ''))
        add(card, 'p', e.action)
      }
      if (value('platform') !== 'micro') {
        add(card, 'small', e.reply ? '论坛 · 回复 #' + e.reply + (e.vote ? (e.vote > 0 ? ' ↑' : ' ↓') : '') : '论坛 · 发帖')
        add(card, 'p', e.forum)
      }
    })
    if (!list.children.length) list.textContent = '暂无匹配的记录'
  }
  $('search').oninput = timeline
  $('platform').onchange = $('order').onchange = timeline
  const person = (p, i) => i === -1 ? '报告分析师' : p.actors[i].name
  function researchSteps(p) {
    return p.plan ? 1 + p.sections.length : 0
  }
  function render() {
    const p = project
    setText('projectName', p.title)
    setText('metadata', p.size + ' 位角色　·　' + p.rounds + ' 轮　·　' + p.events.length + ' 条行动' + (p.split ? ' · 双平台独立' : ''))
    if (!running) {
      const completed = Math.floor(p.events.length / p.size)
      $('forkAt').options.length = 0
      for (let i = 0; i <= completed; i++) $('forkAt').add(new Option(i ? '第 ' + i + ' 轮' : '初始关系', i))
      $('forkAt').value = completed
      $('forkTotal').value = p.rounds
      $('forkName').value = Array.from(p.title).slice(0, 24).join('') + ' · 分支'
      $('forkTools').value = p.tools ? '1' : '0'
    }
    setText('source', (p.parent ? '源项目 #' + p.parent + ' · 保留至第 ' + p.forkRound + ' 轮\n' : '') + p.model + '\n' + p.url + '\n\n' + p.material +
      p.news.map(n => '\n第 ' + n.round + ' 轮新增事件：' + n.text).join(''))
    const multiplier = p.split ? 2 : 1
    $('meter').max = 5 + p.size * p.rounds * multiplier
    $('meter').value = 1 + p.events.length * multiplier + (p.draft ? 1 : 0) + researchSteps(p)
    setText('stage', p.report ? '推演完成 · 已保存' : p.draft ? '短动态已保存 · 继续时从论坛开始' : '已保存进度 · 可继续')
    hidden('continuation', running || !!p.report)
    hidden('news', !!p.draft || p.events.length % p.size !== 0 || p.events.length >= p.size * p.rounds)
    hidden('pause', !running || !!p.report)
    const replies = p.events.filter(e => e.reply).length
    const reposts = p.events.filter(e => ['repost', 'quote'].includes(e.type)).length
    setText('stats', '论坛回复 ' + replies + '　转发与引用 ' + reposts + '　外部事件 ' + p.news.length)
    const partial = (p.sections || []).map(s => s.title + '\n' + s.text).join('\n\n')
    setText('result', p.report || partial || '全部角色完成行动后，将生成三节报告。')
    $('outline').textContent = ''
    if (p.plan) p.plan.forEach((item, i) => {
      const label = p.sections[i] ? '命中 ' + p.sections[i].hits + ' 条' : '待撰写'
      add($('outline'), 'p', item.title + ' · 检索「' + item.query + '」' + label).className = 'hint'
      const part = p.sections[i]
      if (!part || !part.sources) return
      const links = add($('outline'), 'div')
      links.className = 'references'
      add(links, 'small', part.suggested ? '本机参考' : '模型引用')
      for (const id of part.sources) {
        const button = add(links, 'button', '#' + id)
        button.onclick = () => {
          $('platform').value = 'both'
          $('search').value = ''
          showView('feed')
          timeline()
          const record = $('record-' + id)
          record.classList.add('selected-record')
          record.scrollIntoView({ block: 'center' })
        }
      }
    })
    for (const tool of p.trace || []) {
      add($('outline'), 'p', '第 ' + tool.section + ' 节 · ' + tool.tool + '「' + tool.query + '」 · 返回 ' + tool.count + ' 条').className = 'hint'
    }
    hidden('export', !p.report)
    graph(p)
    timeline()
    $('talks').textContent = ''
    p.interviews.forEach(item => {
      const entry = add($('talks'), 'div')
      add(entry, 'small', person(p, item.actor) + ' · ' + item.question)
      add(entry, 'pre', item.answer)
      if (item.recalled && item.recalled.length) add(entry, 'small', '采访时提供的记忆 #' + item.recalled.join('、#'))
    })
    $('talks').scrollTop = $('talks').scrollHeight
  }
  function openProject() {
    for (const id of ['query', 'search', 'news']) $(id).value = ''
    $('person').options.length = 0
    for (let i = -1; i < project.size; i++) $('person').add(new Option(person(project, i), i))
    $('person').add(new Option('全部角色 · 依次采访', -2))
    render()
    showView(project.report ? 'analysis' : 'graph')
    go('workspace')
  }
  function lock(on) {
    running = on
    document.querySelectorAll('button, input, textarea, select').forEach(control => {
      if (control.id !== 'pause' && !control.dataset.view && control.id !== 'search') control.disabled = on
    })
  }
  const task = window.PocketTask
  if (task) {
    hidden('notifications', false)
    $('notifications').onclick = () => task.notifications()
  }
  $('earlyPause').onclick = () => {
    task.pause()
    hidden('earlyPause', true)
    setText('launch', '当前请求结束后暂停')
  }
  $('pause').onclick = () => { task.pause(); setText('stage', '当前请求结束后暂停') }
  async function monitor() {
    if (tab === 'home') {
      hidden('earlyPause', false)
      $('earlyPause').disabled = false
      setText('launch', '正在提取角色关系…')
    }
    let seen = -1, enteredReport = false
    for (;;) {
      const revision = task.revision()
      if (seen !== revision) {
        seen = revision
        const state = JSON.parse(task.snapshot())
        if (state.project) {
          const changed = !project || project.id !== state.project.id || tab !== 'workspace'
          project = state.project
          $('news').value = ''
          if (changed) openProject()
          else render()
          const n = project.events.length
          if (n === project.size * project.rounds) {
            if (!enteredReport) showView('analysis')
            enteredReport = true
            setText('stage', project.plan ? '正在撰写报告…' : '正在规划报告…')
          } else setText('stage', '第 ' + (Math.floor(n / project.size) + 1) + ' 轮 · ' + person(project, n % project.size) + (project.split ? (project.draft ? ' · 论坛决策中' : ' · 短动态决策中') : ' 决策中'))
        }
        if (state.done) {
          task.clear()
          if (state.error) throw Error(state.error)
          return
        }
      }
      await new Promise(resolve => setTimeout(resolve, 300))
    }
  }
  function unlock() {
    hidden('earlyPause', true)
    lock(false)
    setText('launch', '开始多角色推演　→')
    if (tab === 'workspace') render()
  }
  async function execute(action) {
    if (running) return
    const fresh = action === 'create', chat = action === 'interview'
    if (fresh && (!value('material') || !value('subject'))) return notice('请填写项目名称和资料')
    if (chat && (!project.report || !value('query'))) return notice('请完成推演后输入采访问题')
    let settings
    try { settings = config() } catch (e) { go('settings'); notice(e.message); return }
    const size = fresh ? +value('size') : project.size
    const rounds = fresh ? +value('count') : project.rounds
    const selected = +value('person')
    const targets = chat && selected === -2 ? project.actors.map((a, i) => i) : [selected]
    const tools = fresh ? value('tools') === '1' : project.tools
    const extra = tools ? 2 - (fresh ? 0 : (project.trace || []).length) : 0
    const split = fresh ? value('channels') === '2' : project.split
    const remaining = (size * rounds - (fresh ? 0 : project.events.length)) * (split ? 2 : 1)
    const calls = chat ? targets.length : extra + remaining + (fresh ? 5 : 4 - researchSteps(project) - (project.draft ? 1 : 0))
    if (chat && project.interviews.length + calls > 20) return notice('每个项目最多保存 20 次采访')
    if (!fresh && (project.url !== settings.url || project.model !== settings.model)) {
      return notice('请切回 ' + project.model + ' · ' + project.url)
    }
    if (!confirm('资料和推演记录将发往 ' + settings.url + '，最多请求 ' + calls +
      ' 次，可能产生费用。资料与结果会保存在本机，密钥不保存。继续？')) return
    notice('')
    lock(true)
    const key = value('key')
    try {
      if (chat) {
        for (const actor of targets) {
          setText('stage', '提问中 · ' + person(project, actor))
          project = await native('interview', Object.assign({ id: project.id, actor, question: value('query') }, settings), key)
          render()
        }
        $('query').value = ''
      } else {
        const args = fresh ? { title: value('subject'), material: value('material'), size, rounds, tools, split } : { id: project.id }
        if (!fresh && !$('news').hidden && value('news')) args.injection = value('news')
        if (!fresh) render()
        if (!task || !task.start(JSON.stringify(Object.assign({ action }, args, settings)), key)) throw Error('无法启动，请在应用内重试')
        await monitor()
      }
    } catch (e) { notice(e.message) }
    finally { unlock() }
  }
  $('launch').onclick = () => execute('create')
  $('resume').onclick = () => execute('step')
  $('interview').onclick = () => execute('interview')
  for (let i = 1; i <= 10; i++) $('forkTotal').add(new Option(i, i))
  $('fork').onclick = async () => {
    const round = +value('forkAt'), rounds = +value('forkTotal'), title = value('forkName')
    if (!title || rounds < round) return notice('请填写分支名称，总轮数不能小于保留轮数')
    const tools = value('forkTools') === '1'
    lock(true)
    try {
      project = await native('fork', { id: project.id, round, rounds, title, tools })
      openProject()
      notice('分支已保存，点击继续推演后才会调用模型')
    } catch (e) { notice(e.message) }
    finally { unlock() }
  }
  $('configExport').onclick = () => {
    const { title, model, actors, size, rounds, news, tools, split } = project
    if (confirm('将导出项目名称、模型名称、角色档案和新增事件，可能含有资料摘录。继续？')) {
      window.PocketFiles.saveConfig(JSON.stringify({ title, model, actors, size, rounds, news, tools, split }, null, 2))
    }
  }
  $('again').onclick = () => {
    if (!confirm('将当前项目资料复制到工作台？工作台上未提交的输入将被覆盖。')) return
    $('subject').value = project.title
    $('material').value = project.material
    $('size').value = project.size
    if (![1, 3, 5, 10].includes(project.rounds) && !$('count').querySelector('option[value="' + project.rounds + '"]')) {
      $('count').add(new Option(project.rounds, project.rounds))
    }
    $('count').value = project.rounds
    $('channels').value = project.split ? '2' : '1'
    $('tools').value = project.tools ? '1' : '0'
    lengthLabel()
    switchMode('deep')
    go('home')
  }
  $('remove').onclick = async () => {
    if (!confirm('永久删除本机项目、资料和全部记录？')) return
    try {
      await native('delete', { id: project.id })
      project = null
      go('projects')
    } catch (e) { notice(e.message) }
  }
  $('export').onclick = () => {
    const p = project
    const lines = ['# ' + p.title, '## 报告', p.report, '## 角色关系']
    p.actors.forEach(a => lines.push(a.name + ' · ' + a.goal + (a.target ? ' · ' + a.relation + ' → ' + a.target : '')))
    if (p.trace && p.trace.length) {
      lines.push('## 报告补查')
      for (const item of p.trace) {
        const sources = item.results.map(row => item.tool === '记录' ? '#' + row['编号'] :
          row.from + ' → ' + row.relation + ' → ' + row.to)
        lines.push('第 ' + item.section + ' 节 · ' + item.tool + '「' + item.query + '」 · ' + (sources.join('、') || '无匹配'))
      }
    }
    lines.push('## 关系证据')
    p.graph.forEach(f => lines.push(f.origin + ' · ' + f.from + ' → ' + (types[f.relation] || f.relation) +
      ' → ' + f.to + (f.quote ? ' · ' + f.quote : '') + (f.record ? ' · #' + f.record : '')))
    lines.push('## 行动记录')
    p.news.forEach(n => lines.push('第 ' + n.round + ' 轮新增事件：' + n.text))
    p.events.forEach((e, i) => lines.push('#' + (i + 1) + ' 第 ' + e.round + ' 轮 · ' + person(p, e.actor) +
      '\n\n' + e.action + '\n\n论坛' + (e.reply ? '回复 #' + e.reply : '发帖') + '：' + e.forum))
    p.interviews.forEach(t => lines.push('## ' + person(p, t.actor) + ' · ' + t.question, t.answer))
    window.PocketFiles.save(lines.join('\n\n'))
  }
  lengthLabel()
  switchMode('deep')
  if (task && task.snapshot() !== '{}') {
    lock(true)
    monitor().catch(e => notice(e.message)).then(unlock)
  }
})()
