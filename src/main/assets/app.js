const el = id => document.getElementById(id)
const show = (id, value) => { el(id).textContent = value }
const keys = ['topic', 'roles', 'eventValue', 'rounds']
const mean = row => (row.reduce((a, b) => a + b) / row.length).toFixed(1)
el('eventValue').oninput = () => show('impact', el('eventValue').value)
function run() {
  show('err', '')
  el('report').hidden = true
  try {
    const { actors, edges, history } = simulate(el('roles').value, +el('rounds').value, +el('eventValue').value)
    const last = history[history.length - 1]
    show('title', el('topic').value || '推演报告')
    show('summary', '平均态度 ' + mean(history[0]) + ' → ' + mean(last) + '，最终支持 ' + last.filter(n => n > 0).length + ' 人')
    show('chart', '')
    for (const row of history) {
      const bar = document.createElement('i')
      bar.style.height = (100 + Number(mean(row))) / 2 + '%'
      if (mean(row) < 0) bar.className = 'low'
      el('chart').appendChild(bar)
    }
    show('scores', actors.map((a, i) => a.name + '　' + a.initial + ' → ' + last[i]).join('\n'))
    show('trace', history.map((row, i) => '第 ' + i + ' 轮　' + row.join(' / ')).join('\n'))
    const links = []
    edges.forEach((row, i) => row.forEach((w, j) => {
      if (i < j) links.push(actors[i].name + ' ↔ ' + actors[j].name + '　' + w)
    }))
    show('links', links.join('\n'))
    show('who', '')
    actors.forEach((a, i) => el('who').add(new Option(a.name, i)))
    el('who').onchange = el('ask').onchange = () => {
      const i = el('who').selectedIndex
      const top = actors.filter((a, j) => edges[i][j] === Math.max(...edges[i]))
      show('answer', ['我关心的是' + actors[i].motive, '我的态度从 ' + actors[i].initial + ' 变为 ' + last[i],
        '权重最高的是' + top.map(a => a.name).join('、')][el('ask').selectedIndex])
    }
    el('who').onchange()
    el('report').hidden = false
    el('report').scrollIntoView()
    try { localStorage.setItem('last', JSON.stringify(keys.map(k => el(k).value))) }
    catch { show('err', '当前设备无法保存记录') }
  } catch (e) { show('err', e.message) }
}
el('run').onclick = run
el('clear').onclick = () => { localStorage.removeItem('last'); el('report').hidden = true; keys.forEach(k => { el(k).value = el(k).defaultValue }); el('eventValue').oninput() }
try {
  const input = JSON.parse(localStorage.getItem('last'))
  if (input) keys.forEach((k, i) => { el(k).value = input[i] })
} catch {}
el('eventValue').oninput()
