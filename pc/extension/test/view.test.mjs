import assert from 'node:assert/strict'
import test from 'node:test'
import { hostError, viewOf } from '../view.js'

const devices = (over) => ({ type: 'devices', version: '0.1.0', adb: 'adb', devices: [], found: 0, problems: [], ...over })

test('つながった携帯を機種名で出す', () => {
  const v = viewOf(devices({ found: 1, devices: [{ serial: '192.0.2.1:4000', state: 'device', model: 'Pixel 7a' }] }))
  assert.equal(v.status, '1 台つながっています')
  assert.deepEqual(v.devices, [{ name: 'Pixel 7a', serial: '192.0.2.1:4000', text: 'つながっています', ok: true }])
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
