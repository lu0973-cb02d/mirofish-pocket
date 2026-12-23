'use strict'
// The model connection: address, key, checks and the limits sent with each run.
;(() => {
  const $ = id => document.getElementById(id)
  const value = id => $(id).value.trim()
  const vault = window.PocketVault, model = window.PocketModel
  let timer, models = [], asking = '', lastCheck

  function notice(message) {
    clearTimeout(timer)
    $('notice').textContent = message
    $('notice').hidden = !message
    timer = setTimeout(() => { $('notice').hidden = true }, 6000)
  }
  $('notice').onclick = () => notice('')

  function connected() {
    const ready = Boolean(originOf(value('base')) && value('model') && (value('key') || value('base').startsWith('http:')))
    $('connect').classList.toggle('ready', ready)
    $('connection').textContent = ready ? '已配置' : '连接模型'
  }
  function persist() {
    const changes = { model: value('model'), parallel: value('parallel'), output: value('output'), remember: $('remember').checked }
    // An address that is refused may contain a password, so only accepted ones are stored.
    if (!value('base') || originOf(value('base'))) changes.base = value('base')
    writeStore(localStorage, 'settings', changes)
    connected()
  }
  function saveKey() {
    if (!vault || !$('remember').checked || !originOf(value('base'))) return
    const url = endpoint(value('base')), key = keyFor($('key'), url)
    if (key && !vault.save(url, key)) notice('密钥没能保存，本次仍可使用')
  }
  // Drops a key that belongs to another server; load fetches the one saved for this server.
  function addressChanged(load) {
    const origin = originOf(value('base'))
    if ($('key').dataset.origin !== origin) {
      $('key').value = ''
      $('key').dataset.origin = origin
      $('modelChoice').hidden = $('certificate').hidden = true
      $('checkResult').textContent = ''
    }
    if (load && vault && origin && !$('key').value) $('key').value = vault.load(endpoint(value('base')))
    persist()
  }
  function showProvider() {
    const found = PROVIDERS.find(p => p[2] && p[2] === value('base'))
    $('provider').value = found ? found[0] : 'custom'
  }
  $('base').oninput = () => { showProvider(); addressChanged(false) }
  $('base').onchange = () => addressChanged(true)
  $('model').oninput = persist
  $('key').oninput = () => { $('key').dataset.origin = originOf(value('base')); connected() }
  $('key').onchange = saveKey
  $('parallel').onchange = $('output').onchange = persist
  $('remember').onchange = () => {
    if ($('remember').checked) saveKey()
    else if (vault) vault.forget()
    persist()
  }
  for (const [id, name] of PROVIDERS) $('provider').add(new Option(name, id))
  $('provider').onchange = () => {
    const [id, , url] = PROVIDERS.find(p => p[0] === $('provider').value)
    $('base').placeholder = id === 'lan' ? 'http://192.168.1.10:11434/v1' : 'https://服务商域名/v1'
    if (id !== 'custom') $('base').value = url
    addressChanged(true)
  }

  // Throws a sentence for the user when the connection cannot be used.
  function address() {
    const url = endpoint(value('base'))
    const key = keyFor($('key'), url)
    if (!key && !url.startsWith('http:')) throw Error('请填写 API Key')
    return { url, key }
  }
  function config() {
    const { url, key } = address()
    if (!value('model')) throw Error('请填写模型名称')
    saveKey()
    return { url, model: value('model'), key }
  }
  // Switches to the connection a saved project was made with.
  function use(url, name) {
    const base = url.replace(/\/chat\/completions$/, '')
    $('base').value = endpoint(base) === url ? base : url
    $('model').value = name
    showProvider()
    addressChanged(true)
  }

  function check(kind, start) {
    const result = $('checkResult')
    $('certificate').hidden = true
    lastCheck = kind
    if (!model || !model[kind]) { result.textContent = '请在 Android App 中使用'; return }
    try {
      if (!start()) result.textContent = '上一个检查还没结束'
      else {
        asking = originOf(value('base'))
        result.textContent = kind === 'probe' ? '正在测试…' : '正在读取模型列表…'
      }
    } catch (e) { result.textContent = e.message }
  }
  $('probe').onclick = () => check('probe', () => {
    const { url, model: name, key } = config()
    return model.probe(url, key, name)
  })
  $('listModels').onclick = () => check('models', () => {
    const { url, key } = address()
    return model.models(url, key)
  })
  function showModels() {
    const search = value('modelSearch').toLowerCase()
    $('modelPick').options.length = 0
    const found = models.filter(id => id.toLowerCase().includes(search))
    $('modelPick').add(new Option(found.length ? '选择模型 · 共 ' + found.length + ' 个' : '没有匹配的模型', ''))
    for (const id of found) $('modelPick').add(new Option(id, id))
  }
  $('modelSearch').oninput = showModels
  $('modelPick').onchange = () => {
    if (!value('modelPick')) return
    $('model').value = value('modelPick')
    persist()
  }
  window.connectionReply = reply => {
    // The address may have been edited while the request was out.
    if (asking !== originOf(value('base'))) return
    const result = $('checkResult')
    $('certificate').hidden = !reply.certificate
    $('fingerprint').textContent = reply.certificate || ''
    if (reply.kind === 'probe') result.textContent = reply.ok ?
      '连接正常 · 用时 ' + (reply.ms / 1000).toFixed(1) + ' 秒' + (reply.note ? '。' + reply.note : '') : '连接失败：' + reply.error
    else if (reply.error || !reply.items.length) result.textContent = reply.error || '列表是空的，请手动填写模型名称'
    else {
      models = reply.items
      $('modelSearch').value = ''
      $('modelChoice').hidden = false
      showModels()
      result.textContent = '已读到 ' + models.length + ' 个模型，请在下方选择'
    }
  }
  // Tries the same check again, which now has to pass.
  $('trust').onclick = () => {
    if (model.trust($('fingerprint').textContent)) $(lastCheck === 'probe' ? 'probe' : 'listModels').click()
    else $('checkResult').textContent = '没能记下这张证书，请再测试一次连接'
  }
  $('disconnect').onclick = () => {
    if (vault && $('remember').checked && !confirm('清除地址、模型和密钥？本机保存的密钥也会删除。')) return
    if (vault) vault.forget()
    if (model && model.distrust) model.distrust()
    for (const id of ['base', 'model', 'key']) $(id).value = ''
    $('remember').checked = false
    showProvider()
    addressChanged(false)
    notice('已清除连接')
  }

  const saved = readStore(localStorage, 'settings')
  for (const id of ['base', 'model', 'parallel', 'output']) if (saved[id]) $(id).value = saved[id]
  $('remember').checked = Boolean(saved.remember)
  $('rememberLabel').hidden = !vault
  showProvider()
  if ($('base').value) addressChanged(true)

  window.pocketSettings = { notice, config, use, connected,
    limits: () => ({ parallel: +value('parallel') || 3, output: +value('output') || 1 }) }
})()
