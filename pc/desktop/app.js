import { Adb, adbPaths, installAdb, pairingQr, runner } from './adb.js'
import { phonesOf, rowsOf, viewOf } from './view.js'

const $ = (id) => document.getElementById(id)
const SAVED = 'phone'
let desktop, home, windows, adb
let phones = []
let dialer = null
let busy = false

function element(tag, className, text) {
  const e = document.createElement(tag)
  e.className = className
  e.textContent = text
  return e
}

const saved = {
  get: () => { try { return localStorage.getItem(SAVED) } catch { return null } },
  set: (v) => { try { localStorage.setItem(SAVED, v) } catch { /* 覚えられないだけ */ } },
}

function result(text, ok) {
  $('result').hidden = !text
  $('result').className = ok ? '' : 'ng'
  $('result').textContent = text ?? ''
}

/** 1 つ終わるまで次を受けない。 */
async function work(status, block) {
  if (busy) return
  busy = true
  const controls = [...document.querySelectorAll('button, select')].filter((c) => !c.disabled)
  controls.forEach((c) => (c.disabled = true))
  const before = $('status').textContent
  $('status').textContent = status
  try {
    await block()
  } catch (e) {
    $('status').textContent = before
    result(e.message, false)
  }
  controls.forEach((c) => (c.disabled = false))
  busy = false
}

async function findAdb() {
  for (const path of adbPaths(windows, home)) if (await desktop.fs.exists(path)) return new Adb(runner(desktop.childProcess), path, windows)
  // PATH にだけある adb
  const out = await runner(desktop.childProcess)(windows ? 'where.exe' : '/usr/bin/which', ['adb'], 5_000).catch(() => '')
  const path = out.split(/\r?\n/)[0].trim()
  return /[\\/]adb(\.exe)?$/i.test(path) ? new Adb(runner(desktop.childProcess), path, windows) : null
}

const connect = () =>
  work('携帯を探しています…', async () => {
    result('')
    $('intro').hidden = true
    home ??= await desktop.os.homedir()
    adb = await findAdb()
    if (!adb) return show(viewOf({ type: 'no_adb', version: '' }))
    await show(viewOf(await adb.connect()))
  })

async function show(view) {
  $('status').textContent = view.status
  $('install').hidden = !view.install || !windows
  $('pair').hidden = view.install
  if (view.pair) $('pair').open = true
  $('connect').hidden = view.install
  $('connect').textContent = 'もう一度つなぐ'
  const notes = view.devices.filter((d) => !d.ok).map((d) => `${d.name}: ${d.text}`)
  $('problems').replaceChildren(...[...notes, ...view.problems].map((p) => element('p', 'ng', p)))
  phones = phonesOf(view.devices)
  $('phones').hidden = phones.length < 2
  const chosen = phones.find((p) => p.id === saved.get()) ?? phones[0]
  $('phone').replaceChildren(...phones.map((p) => new Option(p.name, p.id, false, p === chosen)))
  await load(chosen)
}

async function load(phone) {
  $('calls').replaceChildren()
  $('dialer').textContent = ''
  dialer = null
  if (!phone) return
  $('status').textContent = `${phone.name} の着信履歴を読んでいます…`
  try {
    dialer = await adb.dialer(phone.serial)
    $('dialer').textContent = dialer
      ? `押した番号へ「${dialer}」が発信します。`
      : `まだ発信できません。発信する携帯 (発信係) が ${phone.name} に登録されていません。${phone.name} の夜間着信アプリで「着信履歴から発信」→「QR を読み取る」を押し、発信係の画面の QR を読んでください。`
    $('dialer').className = dialer ? 'sub' : 'ng'
    if (!dialer) $('apps').open = true
  } catch (e) {
    $('dialer').textContent = e.message
    $('dialer').className = 'ng'
    $('apps').open = true
  }
  const rows = rowsOf(await adb.calls(phone.serial), Date.now())
  $('status').textContent = rows.length ? `${phone.name} の着信履歴` : `${phone.name} に着信履歴はありません`
  $('calls').replaceChildren(...rows.map((r) => callRow(phone, r)))
}

function callRow(phone, row) {
  const li = element('li', '', '')
  const button = element('button', 'row', '')
  button.append(element('b', row.missed ? 'ng' : '', row.title), element('span', '', row.sub))
  button.disabled = !row.number || !dialer
  button.addEventListener('click', () => {
    document.querySelectorAll('.ask').forEach((a) => a.remove())
    const ask = element('div', 'ask', '')
    const go = element('button', 'go', `「${dialer}」から発信する`)
    const cancel = element('button', '', 'やめる')
    cancel.addEventListener('click', () => ask.remove())
    go.addEventListener('click', () => {
      ask.remove()
      const status = $('status').textContent
      work(`${row.title} への発信を頼んでいます…`, async () => {
        result('')
        result(await adb.dial(phone.serial, row.number), true)
      }).then(() => { $('status').textContent = status; $('result').scrollIntoView({ block: 'center' }) })
    })
    ask.append(go, cancel)
    li.append(ask)
    go.focus()
  })
  li.append(button)
  return li
}

$('connect').addEventListener('click', connect)
$('phone').addEventListener('change', () => {
  const phone = phones.find((p) => p.id === $('phone').value)
  saved.set(phone.id)
  work('読んでいます…', () => load(phone))
})
$('install-adb').addEventListener('click', async () => {
  await work('adb を入れています…', () => installAdb(runner(desktop.childProcess), desktop.fs, home))
  if (await desktop.fs.exists(adbPaths(windows, home).at(-1))) connect()
  else if ($('result').hidden) result('adb を入れられませんでした', false)
})
$('pair-form').addEventListener('submit', async (e) => {
  e.preventDefault()
  const code = $('code').value
  $('code').value = ''
  let paired = false
  await work('ペア設定しています…', async () => { await adb.pair(code); paired = true })
  if (paired) { $('pair').open = false; connect() }
})

async function storage() {
  const [db, assets] = await Promise.all([claude.use('db'), claude.use('assets')])
  if (!db || !assets) throw new Error('保存場所を使えません。Claude デスクトップアプリにサインインしているか確かめてください')
  return { db, assets }
}
$('report-send').addEventListener('click', () =>
  work('状態を集めています…', async () => {
    result('')
    if (!adb) throw new Error('先に「つなぐ」を押してください')
    const status = $('status').textContent
    const { db, assets } = await storage()
    const phone = phones.find((p) => p.id === $('phone').value)
    const at = new Date().toISOString()
    const doc = { at, shown: $('problems').textContent.slice(0, 2000), text: await adb.report(phone?.serial), screen: null, screenError: null }
    if (phone && $('report-screen').checked) {
      try { doc.screen = (await assets.upload(await adb.screen(phone.serial))).id } catch (e) { doc.screenError = e.message }
    }
    await db.doc(`reports/${at.replace(/\W/g, '')}`).set(doc)
    $('status').textContent = status
    result(`状態を送りました${doc.screen ? ' (画面の写しつき)' : ''}。Claude に「送った」と伝えてください。${doc.screenError ?? ''}`, true)
  }))
$('report-clear').addEventListener('click', () =>
  work('消しています…', async () => {
    result('')
    const { db, assets } = await storage()
    const { docs } = await db.collection('reports').get()
    for (const d of docs) {
      const { screen } = d.data()
      if (screen) await assets.delete(screen)
      await db.doc(`reports/${d.id}`).delete()
    }
    $('status').textContent = '「もう一度つなぐ」を押してください'
    result(`${docs.length} 件を消しました`, true)
  }))

for (const li of document.querySelectorAll('#apps li')) {
  if (globalThis.qrcode) drawQr(li.querySelector('canvas'), li.querySelector('a').href, 180)
  else li.querySelector('canvas').hidden = true
}

/** 携帯に読ませる QR。黒地の画面でも読めるよう、白い余白ごと描く。 */
function drawQr(c, text, width) {
  const qr = globalThis.qrcode(0, 'M')
  qr.addData(text)
  qr.make()
  const n = qr.getModuleCount() + 8
  const size = Math.floor(width / n)
  c.width = c.height = n * size
  const g = c.getContext('2d')
  g.fillStyle = '#fff'
  g.fillRect(0, 0, c.width, c.height)
  g.fillStyle = '#000'
  for (let y = 0; y < n - 8; y++) for (let x = 0; x < n - 8; x++) if (qr.isDark(y, x)) g.fillRect((x + 4) * size, (y + 4) * size, size, size)
}

let cancelQr = () => {}
$('qr-cancel').addEventListener('click', () => cancelQr())
$('qr-button').addEventListener('click', async () => {
  let paired = false
  await work('QR を読み取るのを待っています…', async () => {
    result('')
    if (!globalThis.qrcode) throw new Error('QR を作る部品を読み込めません。6 桁のコードを使ってください')
    const secret = pairingQr()
    let stop = false
    cancelQr = () => { stop = true; $('qr-box').hidden = true }
    drawQr($('qr'), secret.text, 280)
    $('qr-box').hidden = false
    $('qr-cancel').disabled = false
    $('qr-box').scrollIntoView({ block: 'nearest' })
    try { paired = await adb.pairByQr(secret, () => stop) } finally { $('qr-box').hidden = true }
  })
  if (paired) { $('pair').open = false; connect() }
  else if ($('result').hidden) $('status').textContent = '「もう一度つなぐ」を押してください'
})

function icon() {
  const c = document.createElement('canvas')
  c.width = c.height = 256
  const g = c.getContext('2d')
  g.fillStyle = '#00463c'
  g.beginPath()
  g.roundRect(8, 8, 240, 240, 54)
  g.fill()
  g.translate(38, 38)
  g.scale(7.5, 7.5)
  g.fillStyle = '#fff'
  g.fill(new Path2D('M6.62,10.79c1.44,2.83 3.76,5.14 6.59,6.59l2.2,-2.2c0.27,-0.27 0.67,-0.36 1.02,-0.24 1.12,0.37 2.33,0.57 3.57,0.57 0.55,0 1,0.45 1,1V20c0,0.55 -0.45,1 -1,1 -9.39,0 -17,-7.61 -17,-17 0,-0.55 0.45,-1 1,-1h3.5c0.55,0 1,0.45 1,1 0,1.25 0.2,2.45 0.57,3.57 0.11,0.35 0.03,0.74 -0.25,1.02l-2.2,2.2z'))
  return c.toDataURL('image/png')
}

/** インストールしたアプリの外 (ブラウザや claude.ai の画面) では、入れ方だけを出す。 */
async function outside() {
  const button = $('connect')
  const offer = (state) => {
    const open = state === 'installed' && desktop.install.open
    if (state === 'opened' || state === 'cancelled') return
    button.hidden = !(open || state === 'available')
    button.textContent = open ? 'アプリを開く' : 'アプリとして入れる'
    button.onclick = () => desktop.install[open ? 'open' : 'request']().then(offer, (e) => result(e.message, false))
  }
  button.removeEventListener('click', connect)
  $('status').textContent = 'PC のアプリとして入れて使います'
  $('intro').hidden = false
  $('intro').textContent = 'Windows の Claude デスクトップアプリでこのページを開き、「アプリとして入れる」を押してください。携帯とのやり取りにこの PC の adb を使うので、ブラウザのままでは動きません。'
  offer(await desktop?.install?.state())
}

desktop = await globalThis.claude?.use('desktop')
if (desktop?.fs) {
  desktop.app.dock.setIcon(icon()).catch(console.error)
  windows = (await desktop.os.platform()) === 'win32'
  $('connect').hidden = false
  if ((await desktop.permissions.state('full-access')) === 'granted') connect()
  else {
    $('status').textContent = '「つなぐ」を押してください'
    $('intro').hidden = false
    $('intro').textContent = '初回は、この PC でプログラムを動かす許可を聞かれます。使うのは adb だけです。'
  }
} else {
  await outside()
}
