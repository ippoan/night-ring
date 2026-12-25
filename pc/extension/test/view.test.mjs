import assert from 'node:assert/strict'
import test from 'node:test'
import { choose, dialable, hostError, phonesOf, rowsOf, viewOf } from '../view.js'

const devices = (over) => ({ type: 'devices', version: '0.1.0', adb: 'adb', devices: [], found: 0, problems: [], ...over })

test('つながった携帯を機種名で出す', () => {
  const v = viewOf(devices({ found: 1, devices: [{ serial: '192.0.2.1:4000', state: 'device', model: 'Pixel 7a', id: 'A' }] }))
  assert.equal(v.status, '1 台つながっています')
  assert.deepEqual(v.devices, [{ name: 'Pixel 7a', serial: '192.0.2.1:4000', id: 'A', text: 'つながっています', ok: true }])
  assert.deepEqual([v.problems, v.pair], [[], false])
})

test('見つからなければ理由とペア設定を出す', () => {
  const v = viewOf(devices())
  assert.match(v.problems[0], /同じ Wi-Fi/)
  assert.equal(v.pair, true)
})

test('USB だけでつながっているときは、無線が無くても困りごとにしない', () => {
  const v = viewOf(devices({ devices: [{ serial: 'X', state: 'device', model: null }] }))
  assert.deepEqual([v.devices[0].name, v.problems, v.pair], ['X', [], false])
})

test('許可待ちはつながった数に入れない', () => {
  const v = viewOf(devices({ devices: [{ serial: 'X', state: 'unauthorized', model: null }], found: 1 }))
  assert.equal(v.status, 'つながっている携帯はありません')
  assert.equal(v.devices[0].text, '携帯の画面で許可してください')
})

test('adb なしと失敗', () => {
  assert.equal(viewOf({ type: 'no_adb', version: '0.1.0' }).install, true)
  assert.deepEqual(viewOf({ type: 'error', message: 'だめ' }).problems, ['だめ'])
  assert.match(viewOf({ type: '?' }).problems[0], /版を揃えて/)
})

test('host が無いときは入れ方を出す', () => {
  assert.match(hostError('Specified native messaging host not found.'), /adb-connect\.msi/)
  assert.match(hostError(undefined), /理由は不明/)
})

const dev = (id, name, serial = id, ok = true) => ({ id, name, serial, ok })

test('同じ携帯の USB と無線は 1 台にし、同じ機種は末尾で見分ける', () => {
  assert.deepEqual(phonesOf([dev('AAAA1111', 'P', 'usb'), dev('AAAA1111', 'P', 'wifi'), dev('X', 'Q', 'x', false)]), [
    { id: 'AAAA1111', serial: 'usb', name: 'P' },
  ])
  assert.deepEqual(phonesOf([dev('AAAA1111', 'P'), dev('BBBB2222', 'P')]).map((p) => p.name), ['P (…1111)', 'P (…2222)'])
})

test('読む携帯と発信する携帯は必ず別々', () => {
  const phones = [dev('A', 'a'), dev('B', 'b'), dev('C', 'c')]
  assert.deepEqual(choose(phones, null), { from: 'A', to: 'B' })
  assert.deepEqual(choose(phones, { from: 'C', to: 'A' }), { from: 'C', to: 'A' })
  assert.deepEqual(choose(phones, { from: 'B', to: 'B' }), { from: 'B', to: 'A' })
  assert.deepEqual(choose(phones, { from: undefined, to: 'A' }), { from: 'B', to: 'A' })
  assert.deepEqual(choose(phones, { from: 'なくなった', to: 'A' }), { from: 'B', to: 'A' })
})

test('履歴を行にする。続けて同じ番号ならまとめる', () => {
  const now = new Date(2027, 0, 10, 12).getTime()
  const at = (d, h) => new Date(2027, 0, d, h, 5).getTime()
  const rows = rowsOf(
    [
      { number: '0312345678', name: null, kind: 'missed', date: at(10, 9) },
      { number: '0312345678', name: null, kind: 'missed', date: at(10, 8) },
      { number: '09000000000', name: '山田', kind: 'answered', date: at(9, 23) },
      { number: null, name: null, kind: 'missed', date: at(1, 0) },
      { number: null, name: null, kind: 'missed', date: at(1, 0) },
    ],
    now,
  )
  assert.deepEqual(rows[0], { number: '0312345678', title: '0312345678', sub: '今日 9:05 ・ 不在 2 回', missed: true })
  assert.deepEqual(rows[1], { number: '09000000000', title: '山田', sub: '09000000000 ・ 昨日 23:05 ・ 応答', missed: false })
  assert.equal(rows.length, 4, '番号なしは別人かもしれないのでまとめない')
  assert.deepEqual([rows[2].number, rows[2].sub], [null, '1/1 0:05 ・ 不在'])
})

test('発信できる番号', () => {
  assert.ok(dialable('+81312345678') && dialable('110'))
  for (const n of [null, '', '*21*090#', '03-1234', '12']) assert.ok(!dialable(n), String(n))
})
