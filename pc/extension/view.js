// host の答えを、画面に出す形へ直す (DOM にも chrome にも触らない)

const STATES = {
  device: { text: 'つながっています', ok: true },
  unauthorized: { text: '携帯の画面で許可してください', ok: false },
  offline: { text: '応答がありません', ok: false },
}

export function viewOf(reply) {
  const base = { status: '', devices: [], problems: [], install: false, pair: false, detail: '' }
  if (reply.type === 'no_adb') return { ...base, status: 'adb がありません', install: true, detail: `host ${reply.version}` }
  if (reply.type === 'error') return { ...base, status: 'つなげませんでした', problems: [reply.message], pair: true }
  if (reply.type !== 'devices') return { ...base, status: 'host の答えを読めません', problems: ['host と拡張の版を揃えてください'] }
  const devices = reply.devices.map((d) => {
    const s = STATES[d.state] ?? { text: d.state, ok: false }
    return { name: d.model ?? d.serial, serial: d.serial, ...s }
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
