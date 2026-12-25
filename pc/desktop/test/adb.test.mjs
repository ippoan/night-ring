import assert from 'node:assert/strict'
import { test } from 'node:test'
import { Adb, callsError, pairingQr, parseBroadcast, parseCalls, parseDevices, parseServices } from '../adb.js'

test('携帯の一覧を読む', () => {
  const out = '* daemon started successfully\r\nList of devices attached\r\n192.168.11.49:42479    device product:lynx model:Pixel_7a transport_id:5\r\nABC\tunauthorized usb:7-1\r\nadb-A (2)._adb-tls-connect._tcp device model:X\r\n\r\n'
  assert.deepEqual(parseDevices(out), [
    { serial: '192.168.11.49:42479', state: 'device', model: 'Pixel 7a', id: null },
    { serial: 'ABC', state: 'unauthorized', model: null, id: null },
    { serial: 'adb-A (2)._adb-tls-connect._tcp', state: 'device', model: 'X', id: null },
  ])
})

test('無線の携帯を読む', () => {
  const out = `List of discovered mdns services
adb-A\t_adb-tls-connect._tcp\t192.168.11.49:42479
adb-A\t_adb-tls-connect._tcp.\t[fe80::1]:42479
adb-A\t_adb-tls-pairing._tcp\t192.168.11.49:39001
other\t_adb._tcp\t192.168.11.50:5555
bad\t_adb-tls-connect._tcp\t-s:1
zero\t_adb-tls-connect._tcp\t192.168.11.51:0`
  assert.deepEqual(parseServices(out).map((s) => [s.pairing, s.address]), [[false, '192.168.11.49:42479'], [true, '192.168.11.49:39001']])
})

test('着信履歴を読む', () => {
  const calls = parseCalls(`Row: 0 number=0312345678, type=3, date=1798168727342, duration=0, name=\r
Row: 1 number=0312345678, type=2, date=1798168671559, duration=0, name=発信は出さない
Row: 2 number=09000000000, type=1, date=1798018415746, duration=1648, name=山田, name=x, 太郎
Row: 3 number=-1, type=9, date=1798018414000, duration=0, name=NULL
Row: 4 こわれた行`)
  assert.deepEqual(calls.map((c) => [c.kind, c.number, c.name]), [['missed', '0312345678', null], ['answered', '09000000000', '山田, name=x, 太郎'], ['other', null, null]])
  assert.match(callsError('Error while accessing provider\njava.lang.SecurityException: Permission Denial'), /古く/)
  assert.equal(callsError('No result found.\n'), null)
  assert.equal(callsError('Row: 0 number=1, name=Permission Denial'), null)
})

test('夜間着信アプリの答えを読む', () => {
  assert.deepEqual(parseBroadcast('Broadcasting: Intent { }\nBroadcast completed: result=1, data="SHV43"\n'), { ok: true, data: 'SHV43' })
  assert.deepEqual(parseBroadcast('Broadcast completed: result=0, data=""'), { ok: false, data: '' })
  assert.equal(parseBroadcast('Broadcast completed: result=0\n'), null)
})

test('発信は 1 回だけ頼み、おかしな番号は携帯に渡さない', async () => {
  const sent = []
  const adb = (answer) => new Adb(async (_, args) => { sent.push(args.at(-1)); return answer() }, 'adb')
  assert.equal(await adb(() => 'Broadcast completed: result=1, data="発信しました"').dial('x', '0312345678'), '発信しました')
  await assert.rejects(adb(() => { throw new Error('時間切れ') }).dial('x', '0312345678'), /分かりません/)
  await assert.rejects(adb(() => 'Broadcast completed: result=0').dial('x', '0312345678'), /新しい版/)
  await assert.rejects(adb(() => 'Broadcast completed: result=0, data="通話中です"').dial('x', '0312345678'), /通話中/)
  assert.equal(sent.length, 4)
  for (const n of ['*21*0312345678#', '0312345678;reboot', '$(x)', '']) await assert.rejects(adb(() => '').dial('x', n), /発信できません/)
  assert.equal(sent.length, 4)
})

test('adb が自分でつないだ携帯も待つ', async () => {
  let asked = 0
  const adb = new Adb(async (_, args) => {
    if (args[0] === 'devices') return ++asked > 2 ? 'adb-A._adb-tls-connect._tcp device model:X' : ''
    return args.includes('getprop') ? 'S1\n' : ''
  }, 'adb')
  const r = await adb.connect()
  assert.deepEqual([r.devices.length, r.devices[0].id, r.problems.length], [1, 'S1', 0])
})

test('残った古い接続は切り、つなぎ直す', async () => {
  const state = { '192.168.0.5:4000': 'offline', 'adb-A (2)._adb-tls-connect._tcp': 'offline', USB1: 'offline' }
  const adb = new Adb(async (_, args) => {
    if (args[0] === 'mdns') return 'adb-A _adb-tls-connect._tcp 192.168.0.5:4000'
    if (args[0] === 'devices') return Object.entries(state).map(([s, v]) => `${s} ${v} model:Pixel_7a`).join('\n')
    if (args[0] === 'disconnect') delete state[args[1]]
    if (args[0] === 'connect') { state[args[1]] ??= 'device'; return `already connected to ${args[1]}` }
    return args.includes('getprop') ? 'S1\n' : ''
  }, 'adb')
  const r = await adb.connect()
  assert.deepEqual(r.devices.map((d) => [d.serial, d.state]), [['USB1', 'offline'], ['192.168.0.5:4000', 'device']])
})

test('不具合の情報。携帯が無くても PC の側は集め、着信履歴は読まない', async () => {
  const sent = []
  const adb = new Adb(async (_, args) => { sent.push(args.join(' ')); if (args[0] === 'version') throw new Error('だめ'); return 'x' }, 'adb')
  assert.match(await adb.report(null), /\$ version\nだめ/)
  assert.equal(sent.length, 3)
  await adb.report('S')
  assert.ok(sent.length > 6 && !sent.some((s) => s.includes('call_log')))
})

test('画面の写しを PNG に戻す', async () => {
  const adb = (out) => new Adb(async () => out, 'adb')
  const blob = await adb('iVBORw0K\r\nGgo=\n').screen('S')
  assert.deepEqual([blob.type, blob.size], ['image/png', 8])
  await assert.rejects(adb('error: closed').screen('S'), /取れません/)
})

test('QR を読んだ携帯だけとペア設定する', async () => {
  const qr = pairingQr()
  assert.match(qr.text, /^WIFI:T:ADB;S:studio-\w{10};P:\w{12};;$/)
  const sent = []
  const adb = new Adb(async (_, args) => {
    if (args[0] === 'mdns') return `other _adb-tls-pairing._tcp 192.168.0.9:1\n${qr.name} _adb-tls-pairing._tcp 192.168.0.5:39001`
    if (args[0] === 'pair') sent.push(args)
    return 'Successfully paired to x'
  }, 'adb')
  assert.equal(await adb.pairByQr(qr, () => false), true)
  assert.deepEqual(sent, [['pair', '192.168.0.5:39001', qr.password]])
  assert.equal(await adb.pairByQr(qr, () => true), false)
})
