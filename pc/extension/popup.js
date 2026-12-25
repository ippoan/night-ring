import { choose, hostError, phonesOf, rowsOf, viewOf } from './view.js'

const HOST = 'org.ippoan.adb_connect'
const $ = (id) => document.getElementById(id)
const controls = [$('retry'), $('load'), $('install-button'), $('pair-form').querySelector('button')]
const SAVED = 'phones'
let phones = []

/** 依頼 1 件ごとに host を起こす。 */
function ask(request) {
  return new Promise((resolve) => {
    const port = chrome.runtime.connectNative(HOST)
    port.onMessage.addListener((reply) => {
      port.disconnect()
      resolve(reply)
    })
    port.onDisconnect.addListener(() => resolve({ type: 'error', message: hostError(chrome.runtime.lastError?.message) }))
    port.postMessage(request)
  })
}

function element(tag, className, text) {
  const e = document.createElement(tag)
  e.className = className
  e.textContent = text
  return e
}

function render(view) {
  $('status').textContent = view.status
  $('devices').replaceChildren(
    ...view.devices.map((d) => {
      const li = element('li', 'device', '')
      const name = element('span', '', d.name)
      name.title = d.serial
      li.append(name, element('span', d.ok ? 'ok' : 'ng', d.text))
      return li
    }),
  )
  $('problems').replaceChildren(...view.problems.map((p) => element('p', 'ng', p)))
  $('install').hidden = !view.install
  $('pair').hidden = view.install
  if (view.pair) $('pair').open = true
  $('detail').textContent = view.detail
  renderPhones(phonesOf(view.devices))
}

// --- 着信履歴から発信 ---

function renderPhones(found) {
  phones = found
  const two = phones.length >= 2
  $('phone').hidden = !phones.length
  $('need-two').hidden = two
  $('pickers').hidden = !two
  $('load').hidden = !two
  $('call-status').textContent = ''
  $('calls').replaceChildren()
  if (two) pick(JSON.parse(localStorage.getItem(SAVED) ?? 'null'))
}

function pick(saved) {
  const { from, to } = choose(phones, saved)
  for (const [id, value] of [['from', from], ['to', to]]) {
    $(id).replaceChildren(...phones.map((p) => new Option(p.name, p.id, false, p.id === value)))
  }
  localStorage.setItem(SAVED, JSON.stringify({ from, to }))
  // 前の携帯の履歴を残さない
  $('calls').replaceChildren()
}

const phone = (id) => phones.find((p) => p.id === $(id).value)

function callRow(row) {
  const li = element('li', 'call', '')
  const button = element('button', '', '')
  button.append(element('span', row.missed ? 'title ng' : 'title', row.title), element('span', 'sub', row.sub))
  button.disabled = !row.number
  button.addEventListener('click', () => {
    document.querySelectorAll('.confirm').forEach((c) => c.remove())
    const confirm = element('div', 'confirm', '')
    const go = element('button', 'go', `${phone('to').name} で発信`)
    const cancel = element('button', '', 'やめる')
    go.addEventListener('click', () => dial(row, confirm))
    cancel.addEventListener('click', () => confirm.remove())
    confirm.append(go, cancel)
    li.append(confirm)
  })
  li.append(button)
  return li
}

async function dial(row, confirm) {
  const to = phone('to')
  confirm.remove()
  $('call-status').textContent = `${to.name} で発信しています…`
  const reply = await ask({ type: 'dial', serial: to.serial, number: row.number })
  $('call-status').textContent =
    reply.type === 'dialed' ? `${to.name} から ${row.title} に発信しました` : (reply.message ?? '発信できませんでした')
}

async function loadCalls() {
  const from = phone('from')
  controls.forEach((c) => (c.disabled = true))
  $('call-status').textContent = '読んでいます…'
  const reply = await ask({ type: 'calls', serial: from.serial })
  controls.forEach((c) => (c.disabled = false))
  // 読んでいる間に携帯を選び直していたら、違う携帯の履歴を出さない
  if (phone('from')?.id !== from.id) return
  const rows = reply.type === 'calls' ? rowsOf(reply.calls, Date.now()) : []
  $('call-status').textContent = reply.type === 'calls' ? (rows.length ? '' : '着信履歴はありません') : reply.message
  $('calls').replaceChildren(...rows.map(callRow))
}

$('load').addEventListener('click', loadCalls)
$('from').addEventListener('change', () => pick({ from: $('from').value, to: $('to').value }))
$('to').addEventListener('change', () => {
  const to = $('to').value
  pick({ from: $('from').value === to ? undefined : $('from').value, to })
})

async function run(request, busy) {
  controls.forEach((c) => (c.disabled = true))
  $('status').textContent = busy
  $('problems').replaceChildren()
  render(viewOf(await ask(request)))
  controls.forEach((c) => (c.disabled = false))
}

$('retry').addEventListener('click', () => run({ type: 'connect' }, '探しています…'))
$('install-button').addEventListener('click', () => run({ type: 'install_adb' }, 'adb を入れています…'))
$('pair-form').addEventListener('submit', (e) => {
  e.preventDefault()
  run({ type: 'pair', code: $('code').value }, 'ペア設定しています…')
})
run({ type: 'connect' }, '探しています…')
