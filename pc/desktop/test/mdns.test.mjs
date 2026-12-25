import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import dgram from 'node:dgram'
import { test } from 'node:test'
import { parseAnswer, parseScript, question, script } from '../mdns.js'

// 実機の Pixel の答えと同じ並び (PTR・NSEC・SRV。名前は圧縮)。名前だけ差し替えてある
const answer = Buffer.concat([
  Buffer.from([0, 0, 0x84, 0, 0, 0, 0, 1, 0, 0, 0, 2]),
  Buffer.from('\x10_adb-tls-connect\x04_tcp\x05local\x00', 'latin1'),
  Buffer.from([0, 12, 0, 1, 0, 0, 0x11, 0x94, 0, 12]), Buffer.from('\x09adb-ABC-x', 'latin1'), Buffer.from([0xc0, 0x0c]),
  Buffer.from([0xc0, 0x33, 0, 47, 0x80, 1, 0, 0, 0, 120, 0, 2, 1, 2]),
  Buffer.from([0xc0, 0x33, 0, 33, 0x80, 1, 0, 0, 0, 120, 0, 8, 0, 0, 0, 0, 0xa5, 0xef, 0xc0, 0x33]),
])

test('携帯の答えを読む', () => {
  assert.deepEqual(parseAnswer(answer), [{ name: 'adb-ABC-x', pairing: false, port: 42479 }])
  const line = `rx 192.168.0.5 ${answer.toString('base64')}`
  assert.deepEqual(parseScript(`if 192.168.0.2\r\n${line}\r\n${line}\r\n`), {
    own: ['192.168.0.2'],
    services: [{ name: 'adb-ABC-x', pairing: false, address: '192.168.0.5:42479' }],
  })
})

test('こわれた答えで止まらない', () => {
  for (let i = 0; i < answer.length; i++) parseAnswer(answer.subarray(0, i))
  const loop = Buffer.from([0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0xc0, 0x0c, 0, 0])
  assert.deepEqual(parseAnswer(loop), [])
})

test('PowerShell に渡す文に二重引用符が無い', () => assert.ok(!script(1000).includes('"')))

test('Windows で尋ねて答えを受け取る', { skip: process.platform !== 'win32' }, async () => {
  const phone = dgram.createSocket({ type: 'udp4', reuseAddr: true })
  await new Promise((r) => phone.bind(45353, r))
  for (const i of Object.values((await import('node:os')).networkInterfaces()).flat()) {
    if (i.family === 'IPv4') try { phone.addMembership('224.0.0.251', i.address) } catch { /* 入れないものは飛ばす */ }
  }
  phone.on('message', (m, from) => { if (Buffer.compare(m, question()) === 0) phone.send(answer, from.port, from.address) })
  const child = spawn('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command', script(3000, 45353)])
  let out = ''
  child.stdout.on('data', (d) => (out += d))
  child.stderr.on('data', (d) => (out += d))
  await new Promise((r) => child.on('close', r))
  phone.close()
  const { services, own } = parseScript(out)
  assert.ok(own.length, out)
  assert.equal(services[0]?.name, 'adb-ABC-x', out)
})
