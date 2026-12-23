'use strict'
;(() => {
  const $ = id => document.getElementById(id)
  const value = id => $(id).value.trim()
  const hidden = (id, state) => { $(id).hidden = state }
  const setText = (id, text) => { $(id).textContent = text }
  const tabs = ['home', 'projects', 'settings', 'workspace']
  const modes = ['deep', 'quick', 'local']
  const views = ['graph', 'feed', 'analysis', 'chat']
  const pocket = window.pocketSettings, task = window.PocketTask
  const notice = pocket.notice
  let project, pending, job, drawn = {}, page = 0, selected = 0
  let mode = 'deep', tab = 'home', lastTab = 'home', view = 'graph', viewChosen = false
  const locks = () => applyLocks(document)
  const live = p => Boolean(job && p && job.id === p.id)
  function add(parent, tag, content) {
    const node = document.createElement(tag)
    if (content != null) node.textContent = content
    parent.appendChild(node)
    return node
  }
  // Leaves the node alone when nothing changed, so that a selection or scroll position survives.
  function put(id, text) { if ($(id).textContent !== text) setText(id, text) }
  function keyed(node, key) {
    node.dataset.key = key
    return node
  }
  function fixedNote(parent, list, key) {
    if (!list || !list.length) return
    const detail = keyed(add(parent, 'details'), key)
    detail.className = 'fixed'
    add(detail, 'summary', '已自动修正')
    list.forEach(text => add(detail, 'p', text).className = 'hint')
  }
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
  // "list" and "open" answer at once, also while a run or another command is busy.
  function read(action, args) {
    if (!window.PocketStudio) throw Error('请在 Android 应用中打开本机工作台')
    const result = JSON.parse(window.PocketStudio.read(JSON.stringify(Object.assign({ action }, args))))
    if (result.error) throw Error(result.error)
    return result
  }
  window.studioNote = text => {
    put('stage', text)
    hidden('cancelWait', false)
  }
  $('cancelWait').onclick = () => window.PocketStudio.cancel()
  // A command's answer may arrive after another project was opened; it must not replace that one.
  const viewing = id => Boolean(project && project.id === id)
  function update(next) {
    if (viewing(next.id)) project = next
  }
  window.studioReply = result => {
    const call = pending
    pending = null
    if (call) result.error ? call.reject(Object.assign(Error(result.error), { code: result.code })) : call.resolve(result)
  }
  function go(next) {
    if (next === 'settings' && tab !== 'settings') lastTab = tab
    tab = next
    tabs.forEach(t => hidden(t, t !== tab))
    document.querySelectorAll('[data-tab]').forEach(btn =>
      btn.classList.toggle('active', btn.dataset.tab === (tab === 'workspace' ? 'projects' : tab)))
    window.scrollTo(0, 0)
    if (tab === 'projects') library()
    if (tab === 'workspace' && project) render()
  }
  document.querySelectorAll('[data-tab]').forEach(btn => { btn.onclick = () => go(btn.dataset.tab) })
  window.pocketBack = () => {
    // Only the background service survives leaving: quick runs and interviews do not.
    if (busy.quick) { notice('快速推演不在后台运行，请先停止再返回'); return true }
    if (tab === 'home') {
      if (busy.other) notice('当前操作不在后台运行，请等它结束')
      return busy.other
    }
    go(tab === 'workspace' ? 'projects' : tab === 'settings' ? lastTab : 'home')
    return true
  }
  $('back').onclick = () => go('projects')
  $('connect').onclick = () => go('settings')
  $('apply').onclick = () => {
    try { pocket.config(); notice(''); pocket.connected(); go(lastTab) } catch (e) { notice(e.message) }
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
    hidden('schemaSettings', mode !== 'deep')
    hidden('channelsLabel', mode !== 'deep')
    hidden('toolsLabel', mode !== 'deep')
    hidden('sizeLabel', mode !== 'deep')
    hidden('launch', mode !== 'deep')
    hidden('start', mode !== 'quick')
    hidden('quickResults', mode !== 'quick')
    updateCost()
  }
  for (let i = 0; i < 24; i++) $('startHour').add(new Option(('0' + i).slice(-2) + ':00', i))
  $('startHour').value = 8
  function budget(id) { return [0, 2, 15][+value(id)] }
  function options() {
    const material = value('material')
    return { material, review: value('review') === '1', size: +value('size'), rounds: +value('count'), tools: budget('tools') > 0,
      budget: budget('tools'), split: value('channels') !== '1', scheduledMode: value('channels') === '3',
      startHour: +value('startHour'), minutes: +value('minutes'), forumMinutes: +value('forumMinutes'),
      advanced: value('schema') === '1' || material.length > 10000 }
  }
  function updateCost() {
    const deep = mode === 'deep', p = options()
    hidden('schedule', !deep || !p.scheduledMode)
    const calls = deep ? 5 + p.budget + preparation(p) + p.rounds * p.size * (p.split ? 2 : 1) : 2 + p.rounds
    setText('cost', '最多约 ' + calls + ' 次模型调用，出错重试和截断重发会另外计数 · ' + (deep ? '逐步存档，按实际请求计费' : '共享对话，关闭后不保存'))
  }
  modes.forEach(m => { $(m).onclick = () => switchMode(m) })
  $('schema').onchange = $('channels').onchange = $('tools').onchange = $('size').onchange = $('count').onchange = updateCost
  function lengthLabel() {
    updateCost()
    setText('length', $('material').value.length + ' / 80000')
    setText('example', value('material') === $('material').defaultValue ? '清空示例' : '恢复示例')
  }
  const keep = ids => saveDraft(localStorage, $, ids)
  for (const id of DRAFT) {
    $(id).addEventListener('input', () => keep([id]))
    $(id).addEventListener('change', () => keep([id]))
  }
  // Questions and events that were not sent yet come back with the project they were typed for.
  const TYPED = ['query', 'news']
  const remember = () => writeStore(localStorage, 'typed', { id: project.id, query: value('query'), news: value('news') })
  for (const id of TYPED) $(id).addEventListener('input', remember)
  $('material').oninput = lengthLabel
  $('example').onclick = () => {
    const clear = value('material') === $('material').defaultValue
    if (!clear && (value('material') || value('subject')) && !confirm('覆盖当前资料和标题？')) return
    for (const id of ['subject', 'material']) $(id).value = clear ? '' : $(id).defaultValue
    keep(['subject', 'material'])
    lengthLabel()
  }
  $('import').onclick = () => window.PocketFiles.pick()
  window.documentReply = (text, message) => {
    if (text) {
      const existing = value('material') === $('material').defaultValue ? '' : value('material')
      const combined = existing ? existing + '\n\n' + text : text
      if (combined.length > 80000) return notice('合并后超过八万字符，请精简后重试')
      if (!existing) $('subject').value = text.split('\n')[0].slice(0, 28)
      $('material').value = combined
      keep(['subject', 'material'])
      lengthLabel()
    }
    notice(message)
  }
  function library() {
    const list = $('library')
    let items
    try { items = read('list').items }
    catch (e) { list.textContent = e.message; return }
    list.textContent = items.length ? '' : '还没有项目。回到工作台开始多角色推演。'
    if (job) items.sort((a, b) => (b.id === job.id) - (a.id === job.id))
    for (let item of items) {
      // The running job is ahead of what the list read from disk.
      if (job && item.id === job.id)
        item = Object.assign({}, item, { state: 'running', done: Math.floor(job.events.length / job.size) })
      const btn = add(list, 'button', item.title)
      btn.className = 'project'
      add(btn, 'small', listLine(item))
      btn.onclick = () => {
        try {
          project = job && job.id === item.id ? job : read('open', { id: item.id })
          openProject(true)
        } catch (e) { notice(e.message) }
      }
    }
  }
  function showView(next) {
    view = next
    views.forEach(t => hidden(t, t !== next))
    document.querySelectorAll('[data-view]').forEach(btn => btn.classList.toggle('active', btn.dataset.view === view))
  }
  document.querySelectorAll('[data-view]').forEach(btn => {
    btn.onclick = () => { viewChosen = true; showView(btn.dataset.view) }
  })
  function evidence(p, panel) {
    const card = add(panel, 'section')
    add(card, 'h2', '关系证据')
    if (p.ontology) {
      const schema = keyed(add(card, 'details'), 'ontology')
      schema.id = 'ontology'
      add(schema, 'summary', '图谱本体 · 已处理 ' + p.indexed + ' / ' + Math.ceil(p.material.length / 4000) + ' 块')
      add(schema, 'p', p.ontology.types.join(' · '))
      p.ontology.edges.forEach(e => add(schema, 'p', e.fromKind + ' → ' + e.relation + ' → ' + e.toKind))
      p.ontology.aliases.forEach(e => add(schema, 'p', '别名 · ' + e.name + ' · ' + e.names.join('、')))
    }
    const entities = new Map(p.actors.map(a => [a.name, a.kind]))
    for (const f of p.graph) {
      if (!entities.has(f.from)) entities.set(f.from, f.fromKind || '资料实体')
      if (!entities.has(f.to)) entities.set(f.to, f.toKind || '资料实体')
    }
    const typesMenu = add(card, 'select')
    typesMenu.id = 'entityType'
    keyed(typesMenu, 'entityType')
    typesMenu.setAttribute('aria-label', '按类型查看实体')
    typesMenu.add(new Option('所有类型', ''))
    for (const kind of new Set(entities.values())) typesMenu.add(new Option(kind, kind))
    const entity = add(card, 'select')
    entity.id = 'entityName'
    keyed(entity, 'entityName')
    entity.setAttribute('aria-label', '选择实体')
    const summary = add(card, 'p')
    summary.className = 'hint'
    const input = add(card, 'input')
    input.placeholder = '查找实体、关系或原文'
    input.type = 'search'
    input.setAttribute('aria-label', '查找实体、关系或原文')
    keyed(input, 'find')
    const round = add(card, 'select')
    round.setAttribute('aria-label', '图谱时间线')
    keyed(round, 'timeline')
    round.add(new Option('全部轮次', -1))
    round.add(new Option('初始资料与假设', 0))
    for (let n = 1; n <= Math.floor(p.events.length / p.size); n++) round.add(new Option('第 ' + n + ' 轮行动', n))
    const list = add(card, 'div')
    list.id = 'facts'
    keyed(list, 'facts')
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
        const rel = f.origin === '模拟行动' ? (TYPES[f.relation] || f.relation) : f.relation
        const line = f.from + ' → ' + rel + ' → ' + f.to
        if (!(line + (f.quote || '')).toLowerCase().includes(input.value.trim().toLowerCase())) continue
        if (accepted.has(f.from)) outgoing++
        if (accepted.has(f.to)) incoming++
        const row = add(list, 'div')
        add(row, 'p', line)
        add(row, 'small', f.origin + (f.record ? ' · 第 ' + f.round + ' 轮 #' + f.record + ' → #' + f.target : ''))
        if (f.until && f.until <= +$('historyAt').value) add(row, 'small', ' · 第 ' + f.until + ' 轮起失效')
        if (f.block) add(row, 'small', ' · 第 ' + f.block + ' 块 · 字符位置 ' + (f.offset + 1))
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
    keyed(at, 'historyAt').dataset.follow = ''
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
      if (p.size <= 8) svg('text', { x: a.x, y: a.y + 34, 'text-anchor': 'middle' }, canvas).textContent = [...p.actors[i].name].slice(0, 6).join('')
    })
    const status = add(card, 'div')
    status.id = 'connections'
    const activity = add(panel, 'div')
    const redraw = () => {
      links.textContent = status.textContent = activity.textContent = ''
      const byPair = new Map()
      const events = p.events.filter(e => e.round <= +at.value)
      events.forEach((e, index) => {
        for (const [channel, ref, type] of [['短动态', e.ref, e.type], ['论坛', e.forumRef, e.forumType]]) {
          if (!ref) continue
          const other = p.events[ref - 1].actor
          const id = channel + '/' + e.actor + '/' + other
          if (['follow', 'mute'].includes(type)) byPair.set(id, { e: { actor: e.actor, type }, channel, other, index })
          if (['unfollow', 'unmute'].includes(type)) byPair.delete(id)
        }
      })
      add(status, 'small', '浅色为初始关系 · 绿色为关注 · 橙色为静音')
      byPair.forEach(({ e, channel, other, index }) => {
        const a = points[e.actor], b = points[other]
        svg('line', { x1: a.x, y1: a.y, x2: b.x, y2: b.y, stroke: e.type === 'mute' ? '#d47820' : '#008378', 'stroke-width': 4 }, links)
        add(status, 'p', channel + ' · ' + person(p, e.actor) + ' → ' + TYPES[e.type] + ' → ' + person(p, other) + ' · #' + (index + 1))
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
      fixedNote(entry, [...(actor.fixed || []), ...(actor.profile && actor.profile.fixed || [])], 'actor-fix-' + i)
      if (actor.profile) {
        const cfg = actor.profile
        add(entry, 'p', cfg.bio + ' · ' + cfg.stance)
        add(entry, 'small', (cfg.start === cfg.end ? '全天' : cfg.start + ' 时至 ' + cfg.end + ' 时') +
          ' · 短动态 ' + cfg.micro + '% · 论坛 ' + cfg.forum + '% · 延迟 ' + cfg.delay + ' 分钟 · 影响力 ' + cfg.influence)
      }
      if (!live(p) && !p.pending && !p.events.length) {
        const editor = keyed(add(entry, 'details'), 'edit-' + i)
        add(editor, 'summary', '修改角色类型与目标')
        const kind = keyed(add(add(editor, 'label', '实体类型'), 'input'), 'kind-' + i)
        kind.value = actor.kind
        kind.maxLength = 12
        const goal = keyed(add(add(editor, 'label', '背景和目标'), 'textarea'), 'goal-' + i)
        goal.value = actor.goal
        goal.maxLength = 120
        const activity = {}
        if (actor.profile) for (const [key, label] of [['start', '开始小时'], ['end', '结束小时'], ['micro', '短动态活跃率 %'], ['forum', '论坛活跃率 %']]) {
          const field = keyed(add(add(editor, 'label', label), 'input'), key + '-' + i)
          field.type = 'number'
          field.min = 0
          field.max = ['start', 'end'].includes(key) ? 23 : 100
          field.value = activity[key] = actor.profile[key]
          field.oninput = () => { activity[key] = +field.value }
        }
        const save = add(editor, 'button', '保存角色')
        save.className = 'secondary saveProfile'
        save.onclick = async () => {
          if (busy.job || busy.other) return
          if (!goal.value.trim() || !kind.value.trim()) return notice('请填写类型和目标')
          await working(async () => {
            update(await native('profile', { id: p.id, actor: i, goal: goal.value, kind: kind.value, activity }))
            notice('角色已保存')
          })
        }
      }
      add(entry, 'small', actor.target ? actor.relation + ' → ' + actor.target : '暂无明确的对外关系')
      const notes = events.filter(e => e.actor === i && e.memory)
      const received = events.filter(e => e.reply && p.events[e.reply - 1].actor === i)
      add(entry, 'p', '发起回复 ' + notes.filter(e => e.reply).length + ' · 收到回复 ' + received.length +
        ' · 收到转发或引用 ' + events.filter(e => ['quote', 'repost'].includes(e.type) && p.events[e.ref - 1].actor === i).length).className = 'hint'
      if (notes.length) {
        const detail = keyed(add(entry, 'details'), 'memory-' + i)
        add(detail, 'summary', '角色记忆 · ' + notes.length)
        const search = keyed(add(detail, 'input'), 'memory-find-' + i)
        search.placeholder = '查找该角色的备忘'
        search.setAttribute('aria-label', '查找该角色的备忘')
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
  const forumNames = { post: '发帖', comment: '评论', user: '搜索用户', search: '搜索帖子', refresh: '刷新', trend: '趋势', vote: '投票' }
  function simTime(p, e, forum) {
    if (!p.scheduledMode) return ''
    const t = p.startHour * 60 + (e.round - 1) * (forum ? p.forumMinutes : p.minutes) + p.actors[e.actor].profile.delay
    return '第 ' + (1 + Math.floor(t / 1440)) + ' 天 ' + ('0' + Math.floor(t / 60) % 24).slice(-2) + ':' + ('0' + t % 60).slice(-2) + ' · '
  }
  function timeline(focus) {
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
    const matched = order.filter(({ e }) => {
      if (e.microIdle && e.forumIdle || e.microIdle && value('platform') === 'micro' || e.forumIdle && value('platform') === 'forum') return
      return (e.action + e.forum + p.actors[e.actor].name).toLowerCase().includes(q)
    })
    const count = Math.ceil(matched.length / 40)
    page = pageFor(page, matched.length, focus ? matched.findIndex(row => row.i + 1 === focus) : -1)
    const current = page
    const pages = $('pages')
    pages.textContent = ''
    if (count > 1) {
      for (const index of [current - 1, current, current + 1]) {
        if (index === current) add(pages, 'small', '第 ' + (current + 1) + ' / ' + count + ' 页 · ' + matched.length + ' 条')
        else if (index >= 0 && index < count) add(pages, 'button', index < current ? '上一页' : '下一页').onclick = () => { page = index; timeline() }
      }
    }
    matched.slice(current * 40, (current + 1) * 40).forEach(({ e, i, hits }) => {
      const name = p.actors[e.actor].name
      const card = add(list, 'section')
      card.id = 'record-' + (i + 1)
      if (selected === i + 1) card.className = 'selected-record'
      add(card, 'strong', '#' + (i + 1) + '　' + name)
      add(card, 'p', '第 ' + e.round + ' 轮 · ' + hits + ' 次互动' + (e.model ? ' · 模型 ' + e.model : '')).className = 'hint'
      if (!e.microIdle && value('platform') !== 'forum') {
        add(card, 'small', simTime(p, e, false) + '短动态 · ' + TYPES[e.type] + (e.ref ? ' #' + e.ref : ''))
        add(card, 'p', e.action)
      }
      if (!e.forumIdle && value('platform') !== 'micro') {
        const label = e.reply ? (e.forumType === 'vote' ? '投票 #' : '回复 #') + e.reply + (e.vote ? (e.vote > 0 ? ' ↑' : ' ↓') : '') :
          (forumNames[e.forumType] || TYPES[e.forumType] || '发帖') + (e.forumRef ? ' #' + e.forumRef : '') + (e.search || '')
        add(card, 'small', simTime(p, e, true) + '论坛 · ' + label)
        add(card, 'p', e.forum)
      }
      fixedNote(card, e.fixed, 'fix-' + i)
    })
    if (!list.children.length) list.textContent = '暂无匹配的记录'
  }
  $('search').oninput = $('platform').onchange = $('order').onchange = () => { page = 0; timeline() }
  const person = (p, i) => i === -1 ? '报告分析师' : p.actors[i].name
  function render() {
    const p = project, running = live(p), top = window.scrollY
    const completed = Math.floor(p.events.length / p.size)
    const multiplier = p.split ? 2 : 1, pendingItems = pendingCount(p)
    put('projectName', p.title)
    put('metadata', p.size + ' 位角色　·　' + p.rounds + ' 轮　·　' + p.events.filter(e => !(e.microIdle && e.forumIdle)).length +
      ' 条行动' + (p.split ? ' · 双平台独立' : '') + ' · 实际请求 ' + (p.calls || 0) + ' 次')
    if (changed(drawn, 'fork', [completed])) {
      const follow = $('forkAt').selectedIndex === $('forkAt').options.length - 1
      const chosen = $('forkAt').value
      $('forkAt').options.length = 0
      for (let i = 0; i <= completed; i++) $('forkAt').add(new Option(i ? '第 ' + i + ' 轮' : '初始关系', i))
      $('forkAt').value = follow || !chosen ? completed : chosen
    }
    put('source', (p.scheduledMode ? '模拟时钟 · 从 ' + p.startHour + ' 时开始 · 每轮短动态 ' + p.minutes + ' 分钟，论坛 ' + p.forumMinutes + ' 分钟\n' +
      (p.scheduled || []).map(item => '计划事件 · 第 ' + item.round + ' 轮 · ' + item.text).join('\n') + '\n' : '') + (p.parent ? '源项目 #' + p.parent + ' · 保留至第 ' + p.forkRound + ' 轮\n' : '') + p.model + '\n' + p.url + '\n\n' + p.material +
      p.news.map(n => '\n第 ' + n.round + ' 轮新增事件：' + n.text).join(''))
    const trace = p.trace || []
    hidden('deleteReport', !p.report)
    hidden('agentDetails', !trace.length)
    if (changed(drawn, 'trace', [trace.length])) keepState($('agentLog'), () => {
      $('agentLog').textContent = ''
      trace.forEach((item, i) => {
        const log = keyed(add($('agentLog'), 'details'), 'trace-' + i)
        add(log, 'summary', '第 ' + item.section + ' 节 · ' + item.tool + ' · ' + item.query)
        if (item.time) add(log, 'small', new Date(item.time).toLocaleString())
        add(log, 'pre', JSON.stringify(item.results, null, 2))
      })
    })
    $('meter').max = 5 + p.size * p.rounds * multiplier
    $('meter').value = 1 + p.events.length * multiplier + pendingItems + (p.plan ? 1 + p.sections.length : 0)
    hidden('pauses', !running)
    hidden('continuation', running || !!p.report)
    hidden('news', !!p.pending || p.events.length % p.size !== 0 || p.events.length >= p.size * p.rounds)
    const error = p.lastError
    hidden('lastError', !error || !error.text)
    put('lastError', error && error.text ? error.text + '（' + new Date(error.time).toLocaleString() + '）' : '')
    if (running) progress()
    else put('stage', idleText(p))
    put('stats', '论坛回复 ' + p.events.filter(e => e.reply).length + '　转发与引用 ' +
      p.events.filter(e => ['repost', 'quote'].includes(e.type)).length + '　外部事件 ' + p.news.length)
    put('basis', p.sampling ? '依据：' + p.sampling.total + ' 条记录中抽取 ' + p.sampling.used + ' 条' : '')
    put('result', p.report || sectionsText(p) || '全部角色完成行动后，将生成三节报告。')
    if (changed(drawn, 'outline', [p.plan, (p.sections || []).length, trace.length])) keepState($('outline'), () => outline(p))
    if (changed(drawn, 'graph', [p.events.length, p.actors, (p.graph || []).length, p.ontology, p.indexed, !running && !p.pending])) {
      keepState($('graph'), () => graph(p))
    }
    if (changed(drawn, 'feed', [p.events.length])) keepState($('events'), () => timeline())
    const talks = p.interviews.length
    if (changed(drawn, 'talks', [talks])) {
      keepState($('talks'), () => interviews(p))
      $('talks').scrollTop = $('talks').scrollHeight
    }
    locks()
    if (window.scrollY !== top) window.scrollTo(0, top)
  }
  function outline(p) {
    $('outline').textContent = ''
    if (p.plan) p.plan.forEach((item, i) => {
      const label = p.sections[i] ? '命中 ' + p.sections[i].hits + ' 条' + (p.sections[i].model ? ' · 模型 ' + p.sections[i].model : '') : '待撰写'
      add($('outline'), 'p', item.title + ' · 检索「' + item.query + '」' + label).className = 'hint'
      fixedNote($('outline'), item.fixed, 'plan-fix-' + i)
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
          viewChosen = true
          showView('feed')
          selected = id
          timeline(id)
          $('record-' + id).scrollIntoView({ block: 'center' })
        }
      }
    })
    for (const tool of p.trace || []) {
      add($('outline'), 'p', '第 ' + tool.section + ' 节 · ' + tool.tool + '「' + tool.query + '」 · 返回 ' + tool.count + ' 条').className = 'hint'
    }
  }
  function interviews(p) {
    $('talks').textContent = ''
    p.interviews.forEach((item, i) => {
      const entry = add($('talks'), 'div')
      add(entry, 'small', person(p, item.actor) + ' · ' + item.question + (item.model ? ' · 模型 ' + item.model : ''))
      add(entry, 'pre', item.answer)
      if (item.trace && item.trace.length) {
        const detail = keyed(add(entry, 'details'), 'talk-' + i)
        add(detail, 'summary', '分析师补查 · ' + item.trace.length)
        add(detail, 'pre', JSON.stringify(item.trace, null, 2))
      }
      if (item.recalled && item.recalled.length) add(entry, 'small', '采访时提供的记忆 #' + item.recalled.join('、#'))
    })
  }
  function openProject(fromList) {
    drawn = {}
    page = selected = 0
    viewChosen = false
    $('search').value = ''
    const typed = unsent(readStore(localStorage, 'typed'), project)
    for (const id of TYPED) $(id).value = typed[id]
    for (const id of ['graph', 'events', 'outline', 'talks', 'agentLog']) $(id).textContent = ''
    $('person').options.length = 0
    for (let i = -1; i < project.size; i++) $('person').add(new Option(person(project, i), i))
    $('subset').textContent = ''
    project.actors.forEach((actor, i) => {
      const field = add($('subset'), 'label')
      const check = add(field, 'input')
      check.type = 'checkbox'
      check.value = i
      add(field, 'span', actor.name)
    })
    $('person').add(new Option('勾选多个角色', -3))
    $('person').onchange = () => {
      hidden('subset', value('person') !== '-3')
      hidden('researchChat', value('person') !== '-1')
    }
    hidden('subset', true)
    if (!project.report) $('person').value = '0'
    $('person').onchange()
    $('person').add(new Option('全部角色 · 依次采访', -2))
    $('forkAt').options.length = 0
    $('forkTotal').value = project.rounds
    $('forkName').value = Array.from(project.title).slice(0, 24).join('') + ' · 分支'
    $('forkTools').value = project.budget >= 12 ? '2' : project.tools ? '1' : '0'
    showView(project.report ? 'analysis' : 'graph')
    go('workspace')
    if (fromList) useConnection(project)
  }
  function useConnection(p) {
    let current = ''
    try { current = endpoint(value('base')) } catch {}
    if (current === p.url) return
    pocket.use(p.url, p.model)
    notice('已切到项目使用的模型 ' + p.model + (p.url.startsWith('http:') || value('key') ? '' : '，请在「连接」里填写密钥'))
  }
  if (task) {
    hidden('notifications', false)
    $('notifications').onclick = () => task.notifications()
  }
  $('earlyPause').onclick = () => {
    task.pause()
    $('earlyPause').disabled = true
  }
  $('pause').onclick = () => { task.pause(); progress() }
  $('roundPause').onclick = () => {
    task.pauseAfterRound(!JSON.parse(task.status()).roundPause)
    progress()
  }
  function progress() {
    if (!busy.job) return
    const status = JSON.parse(task.status())
    if (!$('earlyPause').hidden) {
      setText('launch', status.pausing ? '当前请求结束后暂停' : progressText(job, status))
    }
    if (!live(project) || status.calls == null) return
    put('stage', progressText(project, status))
    put('pause', status.pausing ? '当前请求结束后暂停' : '暂停')
    $('pause').disabled = !!status.pausing
    put('roundPause', status.roundPause ? '取消本轮后暂停' : '本轮结束后暂停')
    $('roundPause').disabled = !!status.pausing
  }
  // Follows the background run without taking the user away from what they are looking at.
  async function monitor(fresh) {
    busy.job = true
    locks()
    if (fresh && tab === 'home') {
      hidden('earlyPause', false)
      $('earlyPause').disabled = false
    }
    let revision = -1, announce = fresh, result = {}
    try {
      for (;;) {
        const next = task.revision()
        if (revision !== next) {
          revision = next
          const state = JSON.parse(task.snapshot())
          if (state.project) {
            job = state.project
            if (announce) {
              announce = false
              if (tab === 'home') { project = job; openProject() }
              else {
                notice('项目已建立，可在「项目」里打开')
                if (tab === 'projects') library()
              }
            } else if (live(project)) {
              project = job
              if (job.news.some(n => n.text === value('news'))) {
                $('news').value = ''
                remember()
              }
              if (tab === 'workspace') {
                render()
                if (!viewChosen && !preparation(job) && job.events.length === job.size * job.rounds) showView('analysis')
              }
            }
          }
          if (state.done) {
            result = state
            task.clear()
            break
          }
        }
        progress()
        await new Promise(resolve => setTimeout(resolve, 300))
      }
    } finally {
      busy.job = false
      job = null
      hidden('earlyPause', true)
      setText('launch', '开始多角色推演　→')
      locks()
      if (tab === 'workspace' && project) render()
      if (tab === 'projects') library()
    }
    return result
  }
  async function working(run) {
    busy.other = true
    locks()
    try { await run() }
    catch (e) { notice(e.message); return e }
    finally {
      busy.other = false
      hidden('cancelWait', true)
      if (tab === 'workspace' && project) render()
      locks()
    }
  }
  // The saved project changed models elsewhere: read it again and ask about the difference.
  async function modelChanged(id, settings, retry) {
    if (!viewing(id)) return
    try { project = read('open', { id }) } catch (e) { return notice(e.message) }
    if (switchQuestion(project, settings)) await retry()
  }
  async function switchTo(id, settings) {
    update(await native('switchModel', { id, url: settings.url, model: settings.model }))
  }
  async function execute(action) {
    if (busy.job || busy.other || busy.quick && action !== 'interview') return
    const fresh = action === 'create', chat = action === 'interview'
    if (fresh && (!value('material') || !value('subject'))) return notice('请填写项目名称和资料')
    if (chat && !value('query')) return notice('请输入采访问题')
    let settings, key
    try { ({ key, ...settings } = pocket.config()) } catch (e) { go('settings'); notice(e.message); return }
    const p = fresh ? options() : project
    const selectedPerson = +value('person')
    if (chat && selectedPerson === -1 && !p.report) return notice('报告生成后才能向分析师提问')
    const targets = chat && selectedPerson === -2 ? p.actors.map((a, i) => i) :
      chat && selectedPerson === -3 ? Array.from($('subset').querySelectorAll('input:checked')).map(box => +box.value) : [selectedPerson]
    if (!targets.length) return notice('请选择采访对象')
    const extra = p.tools ? (p.budget || 2) - (p.toolSpent || (p.trace || []).length) : 0
    const remaining = fresh ? p.size * p.rounds * (p.split ? 2 : 1) :
      (p.size * p.rounds - p.events.length) * (p.split ? 2 : 1) - pendingCount(p)
    const investigate = chat && selectedPerson === -1 && value('assist') === '1'
    const calls = chat ? (investigate ? 3 : targets.length) :
      preparation(p) + extra + remaining + (fresh ? 5 : 4 - (p.plan ? 1 + p.sections.length : 0))
    if (chat && p.interviews.length + targets.length > 100) return notice('每个项目最多保存 100 次采访')
    const question = fresh ? '' : switchQuestion(project, settings)
    if (question && !confirm(question)) return
    if (!confirm('资料和推演记录将发往 ' + settings.url + '，最多约 ' + calls +
      ' 次，出错重试和截断重发会另外计数，可能产生费用。资料与结果会保存在本机。继续？')) return
    notice('')
    Object.assign(settings, pocket.limits())
    const id = fresh ? 0 : p.id
    if (chat) {
      const asked = value('query')
      const failed = await working(async () => {
        if (question) await switchTo(id, settings)
        for (const actor of targets) {
          if (viewing(id)) setText('stage', '提问中 · ' + person(p, actor))
          update(await native('interview', Object.assign({ id, actor, investigate, question: asked }, settings), key))
          if (viewing(id)) render()
        }
        if (viewing(id)) {
          $('query').value = ''
          remember()
        }
      })
      if (failed && failed.code === 'model_changed') await modelChanged(id, settings, () => execute(action))
      return
    }
    if (question && (await working(() => switchTo(id, settings)) || !viewing(id))) return
    if (!task) return notice('请在 Android 应用中打开本机工作台')
    const args = fresh ? Object.assign({ title: value('subject') }, p) : { id }
    if (!fresh && !$('news').hidden && value('news')) args.injection = value('news')
    if (task.permission() === 'ask' && !readStore(localStorage, 'settings').askedNotice) {
      writeStore(localStorage, 'settings', { askedNotice: true })
      if (confirm('允许通知后，推演在后台运行时能看到进度、暂停和结果。现在设置？不允许也会照常开始。')) task.requestPermission()
    }
    if (!task.start(JSON.stringify(Object.assign({ action }, args, settings)), key)) return notice('无法启动，请在应用内重试')
    if (!fresh) {
      job = project
      busy.job = true
      render()
    }
    try {
      const state = await monitor(fresh)
      if (state.code === 'model_changed' && !fresh) await modelChanged(id, settings, () => execute(action))
      else if (state.error) notice(state.error)
    } catch (e) { notice(e.message) }
  }
  $('launch').onclick = () => execute('create')
  $('resume').onclick = () => execute('step')
  $('deleteReport').onclick = async () => {
    if (busy.job || busy.other || !confirm('删除报告、调查记录和分析师问答？保留角色行动和角色采访。')) return
    const id = project.id
    await working(async () => {
      update(await native('deleteReport', { id }))
      if (viewing(id)) openProject()
    })
  }
  async function optimize() {
    if (busy.job || busy.other) return
    if (!value('query')) return notice('请先输入采访问题')
    let settings, key
    try { ({ key, ...settings } = pocket.config()) } catch (e) { notice(e.message); return }
    const question = switchQuestion(project, settings)
    if (question && !confirm(question)) return
    if (!confirm('将发送资料和原问题至 ' + settings.url + '，调用一次模型，出错重试和截断重发会另外计数，可能产生费用。继续？')) return
    const id = project.id, asked = value('query')
    const failed = await working(async () => {
      if (question) await switchTo(id, settings)
      const result = await native('optimize', Object.assign({ id, question: asked }, settings, pocket.limits()), key)
      if (viewing(id) && confirm('使用建议问题？\n\n' + result.question)) {
        $('query').value = result.question
        remember()
      }
    })
    if (failed && failed.code === 'model_changed') await modelChanged(id, settings, optimize)
  }
  $('optimize').onclick = optimize
  $('interview').onclick = () => execute('interview')
  for (let i = 1; i <= 72; i++) $('forkTotal').add(new Option(i, i))
  $('fork').onclick = async () => {
    if (busy.job || busy.other) return
    const round = +value('forkAt'), rounds = +value('forkTotal'), title = value('forkName')
    if (!title || rounds < round) return notice('请填写分支名称，总轮数不能小于保留轮数')
    const tools = budget('forkTools') > 0
    const id = project.id
    await working(async () => {
      const branch = await native('fork', { id, round, rounds, title, tools, budget: budget('forkTools') })
      if (!viewing(id)) return
      project = branch
      openProject()
      notice('分支已保存，点击继续推演后才会调用模型')
    })
  }
  // MiroFish Studio reads this file, so a field that is renamed here has to be renamed there too.
  $('configExport').onclick = () => {
    const { title, material, model, actors, size, rounds, news, tools, split, scheduledMode, minutes, forumMinutes, startHour, seed, topics, direction, scheduled, ontology, budget } = project
    if (confirm('将导出项目名称、资料全文、模型名称、角色档案和事件，不含密钥。继续？')) {
      window.PocketFiles.saveAs(title + '.json', 'application/json', JSON.stringify({ title, material, model, actors, size, rounds, news, tools, split, scheduledMode, minutes, forumMinutes, startHour, seed, topics, direction, scheduled, ontology, budget }, null, 2))
    }
  }
  $('again').onclick = () => {
    if (!confirm('将当前项目资料复制到工作台？工作台上未提交的输入将被覆盖。')) return
    $('subject').value = project.title
    $('material').value = project.material
    $('size').value = project.size
    setRounds(project.rounds)
    $('review').value = project.review ? '1' : '0'
    $('schema').value = project.advanced ? '1' : '0'
    for (const id of ['startHour', 'minutes', 'forumMinutes']) if (project[id] != null) $(id).value = project[id]
    $('channels').value = project.scheduledMode ? '3' : project.split ? '2' : '1'
    $('tools').value = project.budget >= 12 ? '2' : project.tools ? '1' : '0'
    keep(DRAFT)
    lengthLabel()
    switchMode('deep')
    go('home')
  }
  function setRounds(rounds) {
    if (!Array.from($('count').options).some(option => +option.value === +rounds)) $('count').add(new Option(rounds, rounds))
    $('count').value = rounds
  }
  $('remove').onclick = async () => {
    if (busy.job || busy.other || !confirm('永久删除本机项目、资料和全部记录？')) return
    const id = project.id
    const failed = await working(async () => {
      await native('delete', { id })
      if (readStore(localStorage, 'typed').id === id) localStorage.removeItem('typed')
    })
    if (failed) return
    if (viewing(id)) {
      project = null
      go('projects')
    } else if (tab === 'projects') library()
  }
  $('export').onclick = () => window.PocketFiles.saveAs(project.title + '.md', 'text/markdown', projectMarkdown(project))
  $('copy').onclick = () => window.PocketFiles.copy(projectMarkdown(project))
  $('share').onclick = () => window.PocketFiles.share(project.title, projectMarkdown(project))
  const draft = readStore(localStorage, 'draft')
  if (draft.count) setRounds(draft.count)
  restoreDraft(localStorage, $)
  lengthLabel()
  switchMode('deep')
  pocket.connected()
  locks()
  // Android may start an interrupted run again by itself, also after the page has loaded.
  function follow(loaded) {
    if (busy.job || task.snapshot() === '{}') return
    if (!loaded) notice('推演在后台接着跑，可在「项目」里查看')
    monitor(loaded).then(state => state.error && notice(state.error), e => notice(e.message))
    if (!loaded && tab === 'projects') library()
  }
  if (task) {
    follow(true)
    setInterval(follow, 2000, false)
  }
})()
