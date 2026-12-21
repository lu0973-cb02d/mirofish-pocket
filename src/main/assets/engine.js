// Each round uses the previous round's positions, never partially updated values.
function simulate(source, rounds, pressure) {
  const actors = source.trim().split(/\r?\n/).filter(line => line.trim()).map(line => {
    const [name, belief, motive, ...extra] = line.split(/[|｜]/).map(s => s.trim())
    if (!name || !belief || !motive || extra.length || name.length > 24 ||
        !Number.isFinite(+belief) || Math.abs(+belief) > 100) throw Error('每行填写 名称 | 初始态度（-100 到 100）| 主要诉求')
    return { name, motive, initial: +belief }
  })
  if (actors.length < 2 || actors.length > 16 || new Set(actors.map(a => a.name)).size !== actors.length)
    throw Error('请填写 2 至 16 个不同的角色')
  if (!Number.isInteger(rounds) || rounds < 1 || rounds > 50 || !Number.isFinite(pressure) || Math.abs(pressure) > 20)
    throw Error('轮次或事件强度超出范围')
  const edges = actors.map((a, i) => actors.map((b, j) => {
    if (i === j) return 0
    const common = [...new Set(a.motive)].filter(c => /[a-z0-9\u4e00-\u9fff]/i.test(c) && b.motive.includes(c)).length
    return 1 + Math.min(common, 5)
  }))
  const history = [actors.map(a => a.initial)]
  for (let r = 0; r < rounds; r++) {
    const prev = history[r]
    history.push(actors.map((actor, i) => {
      const peers = edges[i].reduce((s, w, j) => s + w * prev[j], 0) / edges[i].reduce((s, w) => s + w)
      const score = prev[i] * 0.55 + actor.initial * 0.25 + peers * 0.2 + pressure / (r + 1)
      return Math.round(Math.max(-100, Math.min(score, 100)) * 10) / 10
    }))
  }
  return { actors, edges, history }
}

if (typeof module !== 'undefined') module.exports = simulate
