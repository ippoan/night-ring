import { ask } from './mdns.js'

// adb の呼び出しと、その出力の読み取り。プログラムの動かし方 (run) は外から渡す。読み取りの元は ../host/src/protocol.rs

const RECEIVER = 'org.ippoan.nightring/.DialReceiver'
const ZIP = 'https://dl.google.com/android/repository/platform-tools-latest-windows.zip'
const wait = (ms) => new Promise((r) => setTimeout(r, ms))

export function parseDevices(out) {
  return out
    .split(/\r?\n/)
    .filter((l) => !l.startsWith('List of devices') && !l.startsWith('*'))
    // adb が自分でつないだ携帯は、名前に空白が入ることがある: adb-A (2)._adb-tls-connect._tcp
    .map((l) => /^(\S.*?)\s+(device|offline|unauthorized|authorizing|connecting|recovery|sideload|no permissions)\b(.*)$/.exec(l))
    .filter(Boolean)
    .map(([, serial, state, rest]) => ({
      serial,
      state,
      model: /\bmodel:(\S+)/.exec(rest)?.[1].replaceAll('_', ' ') ?? null,
      id: null,
    }))
}

/** LAN の誰でも名乗れる値なので、IP:ポート の形だけを通す。同じ携帯が複数出たら 1 つにする。 */
export function parseServices(out) {
  const found = []
  for (const line of out.split(/\r?\n/)) {
    const [name, kind, address, extra] = line.trim().split(/\s+/)
    if (!address || extra) continue
    const pairing = kind.startsWith('_adb-tls-pairing._tcp')
    if (!pairing && !kind.startsWith('_adb-tls-connect._tcp')) continue
    if (!/^(\d{1,3}(\.\d{1,3}){3}|\[[0-9a-f:]+\]):[1-9]\d{0,4}$/i.test(address)) continue
    if (!found.some((s) => s.name === name && s.pairing === pairing)) found.push({ name, pairing, address })
  }
  return found
}

const KINDS = { 1: 'answered', 3: 'missed', 4: 'voicemail', 5: 'rejected', 6: 'blocked', 7: 'answered_elsewhere' }

/** 発信 (2) は除く。名前には何でも入りうるので最後に置き、残り全部を名前とみなす。 */
export function parseCalls(out) {
  const text = (s) => (s.trim() === '' || s.trim() === 'NULL' ? null : s.trim())
  return out.split(/\r?\n/).flatMap((line) => {
    const m = /^Row: \d+ number=(.*?), type=(\d+), date=(\d+), duration=\d*, name=(.*)$/.exec(line)
    if (!m || m[2] === '2') return []
    const number = text(m[1])
    // 昔の端末は非通知を -1 などの負の数で記録する
    return [{ number: number?.startsWith('-') ? null : number, kind: KINDS[m[2]] ?? 'other', date: Number(m[3]), name: text(m[4]) }]
  })
}

/** 着信履歴を読めなかった理由。 */
export function callsError(out) {
  if (out.startsWith('Row: ')) return null
  if (/Permission Denial|SecurityException/.test(out)) return 'この携帯の Android は古く、着信履歴を読めません'
  if (/Exception|Error while accessing provider/.test(out)) return '着信履歴を読めません。携帯のロックを一度解除してください'
  return null
}

/** `am broadcast` の答え。受け口が無いと data が付かない。 */
export function parseBroadcast(out) {
  const m = /Broadcast completed: result=(-?\d+)(?:, data="([\s\S]*)")?/.exec(out)
  return m?.[2] === undefined ? null : { ok: m[1] === '1', data: m[2] }
}

export const OLD_APP = 'この携帯の夜間着信アプリには、まだ発信の機能がありません。アプリを開き、「更新」の「今すぐ確認」で新しい版を入れてください'

export class Adb {
  /** @param run (program, args, ms) => Promise<出力>。時間切れと起動の失敗は throw する */
  constructor(run, path, windows = false) {
    this.run = run
    this.windows = windows
    /** この PC のアドレス。見つからないときの手がかり */
    this.own = []
    this.path = path
  }

  call(args, ms = 10_000) {
    return this.run(this.path, args, ms)
  }

  async devices() {
    const devices = parseDevices(await this.call(['devices', '-l']))
    for (const d of devices.filter((d) => d.state === 'device')) {
      d.id = (await this.call(['-s', d.serial, 'shell', 'getprop', 'ro.serialno'], 5_000)).trim() || null
    }
    return devices
  }

  async services() {
    const [byAdb, byUs] = await Promise.all([
      this.call(['mdns', 'services']).then(parseServices),
      this.windows ? ask(this.run).catch(() => null) : null,
    ])
    if (byUs?.own.length) this.own = byUs.own
    // 自分で聞いた答えのほうが新しい
    const found = byUs?.services ?? []
    return [...found, ...byAdb.filter((s) => !found.some((x) => x.name === s.name && x.pairing === s.pairing))]
  }

  /** サーバーを起こした直後は見つかるまで数秒かかる。 */
  async discover(pairing, ms, stop = async () => false) {
    const end = Date.now() + ms
    for (;;) {
      const found = (await this.services()).filter((s) => s.pairing === pairing)
      if (found.length || Date.now() >= end || (await stop())) return found
      await wait(400)
    }
  }

  /** 見つけた携帯すべてにつなぐ。答えは view.js の viewOf に渡す形。 */
  async connect() {
    await this.call(['start-server'], 15_000)
    // ペア設定の済んだ携帯には、adb が自分でつなぐことがある。それも待つ
    const ready = async () => parseDevices(await this.call(['devices', '-l'])).some((d) => d.state === 'device')
    const found = await this.discover(false, (await ready()) ? 1_500 : 10_000, ready)
    const problems = []
    for (const s of found) {
      if (!(await this.call(['connect', s.address], 12_000)).includes('connected to ')) {
        problems.push(`${s.address} につなげません。初めての PC なら、下のペア設定をしてください`)
      }
    }
    if (!found.length && !(await ready()) && this.own.length) problems.push(`この PC のアドレス: ${this.own.join('、')}`)
    let devices = await this.devices()
    // 携帯が Wi-Fi を離れたりポートが変わったりすると、前の接続が offline で残る。
    // 残ったままだと、つなぎ直しも「already connected」で済まされる。一度切ってからつなぐ
    const stale = devices.filter((d) => d.state === 'offline' && /:\d+$|\._adb-tls-connect\._tcp\.?$/.test(d.serial))
    for (const d of stale) await this.call(['disconnect', d.serial], 5_000)
    if (stale.length) {
      for (const s of found) await this.call(['connect', s.address], 12_000)
      devices = await this.devices()
    }
    return { type: 'devices', adb: this.path, devices, found: found.length, problems }
  }

  async pair(code) {
    if (!/^[0-9]{6}$/.test(code)) throw new Error('ペア設定コードは 6 桁の数字です')
    await this.call(['start-server'], 15_000)
    const found = await this.discover(true, 8_000)
    if (!found.length) throw new Error('ペア設定中の携帯が見つかりません。携帯でコードの画面を開いたままにし、PC と同じ Wi-Fi につないでください')
    for (const s of found) {
      if ((await this.call(['pair', s.address, code], 20_000)).includes('Successfully paired')) return
    }
    throw new Error('ペア設定できませんでした。携帯の画面に今出ているコードを入れてください')
  }

  /** QR を読んだ携帯は、QR に書いた名前で名乗る。cancelled() が真になるか 2 分たつまで待つ。 */
  async pairByQr({ name, password }, cancelled) {
    await this.call(['start-server'], 15_000)
    const end = Date.now() + 120_000
    while (Date.now() < end && !cancelled()) {
      const s = (await this.services()).find((s) => s.pairing && s.name === name)
      if (s) {
        if ((await this.call(['pair', s.address, password], 20_000)).includes('Successfully paired')) return true
        throw new Error('ペア設定できませんでした。もう一度 QR を出してください')
      }
      await wait(300)
    }
    if (cancelled()) return false
    throw new Error('QR が読み取られませんでした。携帯が PC と同じ Wi-Fi にあるか確かめてください')
  }

  async calls(serial) {
    const query =
      "content query --uri 'content://call_log/calls?limit=200' --projection number:type:date:duration:name --sort 'date DESC'"
    const out = await this.call(['-s', serial, 'shell', query], 15_000)
    const error = callsError(out)
    if (error) throw new Error(error)
    return parseCalls(out)
  }

  /** 不具合を見るための情報。着信履歴は含めない。携帯につながらなくても、PC の側だけで答える。 */
  async report(serial) {
    const parts = [['devices', '-l'], ['mdns', 'services'], ['version']]
    const shell = [
      'getprop ro.product.model; getprop ro.build.version.release; getprop ro.build.fingerprint',
      'settings get global adb_wifi_enabled; getprop service.adb.tls.port',
      'dumpsys package org.ippoan.nightring | grep -E "versionName|WRITE_SECURE_SETTINGS"',
      'dumpsys activity services org.ippoan.nightring | grep -E "ServiceRecord|isForeground"',
      'ip addr show wlan0',
      `am broadcast -n ${RECEIVER}`,
      'logcat -d -v time -t 1500 -s NightRing AdbDebuggingManager',
    ]
    if (serial) parts.push(...shell.map((c) => ['-s', serial, 'shell', c]))
    let text = ''
    for (const args of parts) {
      const out = await this.call(args, 20_000).catch((e) => e.message)
      text += `$ ${args.at(-1)}\n${out.trim().slice(-60_000)}\n\n`
    }
    return text
  }

  /** 携帯の画面の写し (PNG)。出力は文字として届くので、base64 で受け取る。 */
  async screen(serial) {
    const out = await this.call(['-s', serial, 'exec-out', 'screencap -p | base64'], 30_000)
    const text = out.replace(/\s/g, '')
    if (!text.startsWith('iVBOR')) throw new Error('画面の写しを取れませんでした')
    return new Blob([Uint8Array.from(atob(text), (c) => c.charCodeAt(0))], { type: 'image/png' })
  }

  /** 登録してある発信係の名前。未登録なら null */
  async dialer(serial) {
    const r = parseBroadcast(await this.call(['-s', serial, 'shell', `am broadcast -n ${RECEIVER}`], 15_000))
    if (!r) throw new Error(OLD_APP)
    return r.ok ? r.data : null
  }

  /** 夜間着信アプリに、発信係への頼みを出してもらう。二重に掛かるので、答えが無くてもやり直さない。 */
  async dial(serial, number) {
    // 番号は携帯のシェルに渡る。* と # は転送設定などの操作になる
    if (!/^\+?[0-9]{3,20}$/.test(number)) throw new Error('この番号には発信できません')
    const unknown = '発信したかどうか分かりません。発信係の携帯の画面を確かめてください'
    let out
    try {
      out = await this.call(['-s', serial, 'shell', `am broadcast -n ${RECEIVER} --es number ${number}`], 60_000)
    } catch {
      throw new Error(unknown)
    }
    const r = parseBroadcast(out)
    if (!r) throw new Error(out.includes('Broadcast completed') ? OLD_APP : unknown)
    if (!r.ok) throw new Error(r.data)
    return r.data
  }
}

/** Android の「QR コードによるデバイスのペア設定」が読む形。 */
export function pairingQr() {
  const letters = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789'
  const random = (n) => Array.from(crypto.getRandomValues(new Uint32Array(n)), (x) => letters[x % letters.length]).join('')
  const name = `studio-${random(10)}`
  const password = random(12)
  return { name, password, text: `WIFI:T:ADB;S:${name};P:${password};;` }
}

/** 既にある SDK の adb を優先する。版の違う adb が混ざると、互いにサーバーを止め合う。 */
export function adbPaths(windows, home) {
  if (!windows) return [`${home}/Library/Android/sdk/platform-tools/adb`, `${home}/Android/Sdk/platform-tools/adb`, '/opt/homebrew/bin/adb', '/usr/local/bin/adb', '/usr/bin/adb']
  const local = `${home}\\AppData\\Local`
  return [`${local}\\Android\\Sdk\\platform-tools\\adb.exe`, `${local}\\adb-connect\\platform-tools\\adb.exe`]
}

/** Google の公式の zip を、Windows に付いている curl と tar で入れる。置き場所は Chrome 拡張の host と同じ。 */
export async function installAdb(run, fs, home) {
  const dir = `${home}\\AppData\\Local\\adb-connect`
  const zip = `${dir}\\platform-tools.zip`
  await fs.mkdir(dir, { recursive: true })
  const system = 'C:\\Windows\\System32'
  try {
    await run(`${system}\\curl.exe`, ['--fail', '--silent', '--show-error', '--proto', '=https', '--output', zip, ZIP], 180_000)
    await run(`${system}\\tar.exe`, ['-xf', zip, '-C', dir], 60_000)
  } finally {
    await fs.rm(zip, { force: true })
  }
}

/** desktop.childProcess で動かし、出力をまとめて返す。 */
export const runner = (childProcess) => (program, args, ms) =>
  new Promise((resolve, reject) => {
    const child = childProcess.spawn(program, args)
    let out = ''
    child.stdout.on('data', (s) => (out += s))
    child.stderr.on('data', (s) => (out += s))
    const timer = setTimeout(() => {
      child.kill('SIGKILL').catch(() => {})
      reject(new Error(`adb ${args.find((a) => !a.startsWith('-')) ?? ''} が時間内に終わりません`))
    }, ms)
    const done = () => {
      clearTimeout(timer)
      resolve(out)
    }
    child.on('error', (e) => {
      clearTimeout(timer)
      reject(new Error(`adb を動かせません: ${e.message}`))
    })
    child.on('close', done)
    // start-server は、残ったサーバーが出力を握るので close が来ない
    child.on('exit', () => setTimeout(done, 300))
  })
