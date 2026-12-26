// node --test env.test.mjs
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { test } from 'node:test'
import { hasVolume, newEnv } from './env.mjs'

const example = readFileSync(join(import.meta.dirname, '.env.example'), 'utf8')
const value = (env, key) => env.match(new RegExp(`^${key}=(.*?)\\r?$`, 'm'))?.[1]
const tool = ['QS_PASSWORD', 'MYSQL_ROOT_PASSWORD', 'MYSQL_PASSWORD']
const sample = ['SANDBOX_MYSQL_ROOT_PASSWORD', 'SANDBOX_MYSQL_PASSWORD', 'TARGET_MYSQL_PASSWORD']

test('볼륨이 없으면 모든 비밀번호와 암호화 열쇠를 난수로 채운다', () => {
  const env = newEnv(example, { toolVolume: false, sampleVolume: false })
  const made = [...tool, ...sample, 'QS_SECRET_KEY'].map((key) => value(env, key))
  for (const each of made) assert.match(each, /^[0-9a-f]{48}$/)
  assert.equal(new Set(made).size, made.length)
  assert.doesNotMatch(env, /change_me/)
})

test('이미 있는 볼륨의 비밀번호는 바꾸지 않는다', () => {
  const env = newEnv(example, { toolVolume: true, sampleVolume: false })
  for (const key of tool) assert.equal(value(env, key), value(example, key))
  for (const key of [...sample, 'QS_SECRET_KEY']) assert.match(value(env, key), /^[0-9a-f]{48}$/)
  const kept = newEnv(example, { toolVolume: false, sampleVolume: true })
  for (const key of sample) assert.equal(value(kept, key), value(example, key))
})

test('이름 일부만 같은 다른 프로젝트의 볼륨은 세지 않는다', () => {
  const list = 'qs-ops-check_querysentinel_mysql_data\r\ndocker_querysentinel_sandbox_mysql_data\n'
  assert.equal(hasVolume(list, 'querysentinel_mysql_data'), false)
  assert.equal(hasVolume(list, 'querysentinel_sandbox_mysql_data'), true)
  assert.equal(hasVolume(list, 'querysentinel_mysql_data', 'qs-ops-check'), true)
})
