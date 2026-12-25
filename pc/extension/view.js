// host の答えを、画面に出す形へ直す (DOM にも chrome にも触らない)

const STATES = {
  device: { text: 'つながっています', ok: true },
  unauthorized: { text: '携帯の画面で許可してください', ok: false },
  offline: { text: 'PC から呼んでも応答しません。携帯のワイヤレス デバッグを入れ直してください', ok: false },
}

export function viewOf(reply) {
  const base = { status: '', devices: [], problems: [], install: false, pair: false, detail: '' }
  if (reply.type === 'no_adb') return { ...base, status: 'adb がありません', install: true, detail: `host ${reply.version}` }
  if (reply.type === 'error') return { ...base, status: 'つなげませんでした', problems: [reply.message], pair: true }
  if (reply.type !== 'devices') return { ...base, status: 'host の答えを読めません', problems: ['host と拡張の版を揃えてください'] }
  const devices = reply.devices.map((d) => {
    const s = STATES[d.state] ?? { text: d.state, ok: false }
    return { name: d.model ?? d.serial, serial: d.serial, id: d.id ?? d.serial, ...s }
  })
  const count = devices.filter((d) => d.ok).length
  const problems = [...reply.problems]
  if (!reply.found && !count) {
    problems.push('携帯が見つかりません。ワイヤレスデバッグが ON で、PC と同じ Wi-Fi につながっているか確かめてください')
  }
  return {
    ...base,
    status: count ? `${count} 台つながっています` : 'つながっている携帯はありません',
    devices,
    problems,
    pair: !count,
    detail: `${reply.adb} / host ${reply.version}`,
  }
}

export function hostError(message) {
  if (/not found|forbidden/i.test(message ?? '')) return 'PC 側のプログラムが見つかりません。adb-connect.msi を入れてください'
  return `PC 側のプログラムが途中で終わりました (${message ?? '理由は不明'})`
}

/**
 * 同じ携帯が USB と無線の両方でつながっていても 1 台とみなす。
 * 同じ機種が 2 台あれば、本体の番号の末尾で見分けられるようにする。
 */
export function phonesOf(devices) {
  const phones = devices.filter((d) => d.ok).filter((d, i, all) => all.findIndex((x) => x.id === d.id) === i)
  return phones.map(({ id, serial, name }) => {
    const twin = phones.some((p) => p.id !== id && p.name === name)
    return { id, serial, name: twin ? `${name} (…${id.slice(-4)})` : name }
  })
}

/** 履歴を読む携帯と発信する携帯。前に選んだものを使い、必ず別々にする。 */
export function choose(phones, saved) {
  const has = (id) => phones.some((p) => p.id === id)
  const from = has(saved?.from) ? saved.from : (phones.find((p) => p.id !== saved?.to) ?? phones[0])?.id
  const to = has(saved?.to) && saved.to !== from ? saved.to : phones.find((p) => p.id !== from)?.id
  return { from, to }
}

const KINDS = {
  missed: '不在',
  answered: '応答',
  voicemail: '留守番電話',
  rejected: '拒否',
  blocked: 'ブロック',
  answered_elsewhere: '他の端末で応答',
}

/** 続けて同じ番号からかかってきたものは 1 行にまとめる。 */
export function rowsOf(calls, now) {
  const rows = []
  for (const c of calls) {
    const last = rows.at(-1)
    if (last && c.number && last.number === c.number && last.kind === c.kind) {
      last.count++
      continue
    }
    rows.push({ number: c.number, kind: c.kind, name: c.name, date: c.date, count: 1 })
  }
  return rows.map((r) => ({
    number: dialable(r.number) ? r.number : null,
    title: r.name ?? r.number ?? '番号なし (非通知など)',
    sub: [r.name && r.number, when(r.date, now), (KINDS[r.kind] ?? '着信') + (r.count > 1 ? ` ${r.count} 回` : '')]
      .filter(Boolean)
      .join(' ・ '),
    missed: r.kind === 'missed',
  }))
}

/** host と同じ条件。* や # を含むものは転送設定などの操作になるので発信させない。 */
export const dialable = (number) => /^\+?[0-9]{3,20}$/.test(number ?? '')

function when(ms, now) {
  const d = new Date(ms)
  const time = `${d.getHours()}:${String(d.getMinutes()).padStart(2, '0')}`
  const day = (x) => new Date(x.getFullYear(), x.getMonth(), x.getDate()).getTime()
  const days = Math.round((day(new Date(now)) - day(d)) / 86_400_000)
  if (days === 0) return `今日 ${time}`
  if (days === 1) return `昨日 ${time}`
  return `${d.getMonth() + 1}/${d.getDate()} ${time}`
}
