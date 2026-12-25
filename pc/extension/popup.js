import { hostError, viewOf } from './view.js'

const HOST = 'org.ippoan.adb_connect'
const $ = (id) => document.getElementById(id)
const controls = [$('retry'), $('install-button'), $('pair-form').querySelector('button')]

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
}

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
