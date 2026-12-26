// node --test ci/check-gate.test.mjs
import assert from 'node:assert/strict'
import { execFile } from 'node:child_process'
import { createServer } from 'node:http'
import { join } from 'node:path'
import { test } from 'node:test'

const script = join(import.meta.dirname, 'check-gate.mjs')
const check = (status) => ({ queryId: 1, queryName: '주문', status, reasons: ['느려졌습니다'] })

// status가 배열이면 요청마다 차례로 쓰고, 마지막 값은 계속 쓴다
async function gate(status, body, env = {}, headers = {}) {
  let seen
  const statuses = [status].flat()
  const server = createServer((request, response) => {
    seen = `${request.method} ${request.url} ${request.headers.authorization}`
    const next = statuses.length > 1 ? statuses.shift() : statuses[0]
    response.writeHead(next, headers).end(JSON.stringify(next === 409 ? { detail: '다른 점검이 진행 중입니다.' } : body))
  })
  await new Promise((done) => server.listen(0, '127.0.0.1', done))
  const result = await new Promise((done) => {
    execFile(process.execPath, [script], { env: { ...process.env, QS_URL: `http://127.0.0.1:${server.address().port}/`, QS_API_TOKEN: 'qs_test', ...env } },
      (error, stdout, stderr) => done({ code: error?.code ?? 0, output: stdout + stderr }))
  })
  server.close()
  return { ...result, seen }
}

test('회귀가 없으면 0', async () => {
  const result = await gate(200, [check('OK'), check('WARN')])
  assert.equal(result.code, 0)
  assert.equal(result.seen, 'POST /api/checks/run Bearer qs_test')
})

test('FAIL이 있으면 1, WARN은 정했을 때만 1', async () => {
  assert.equal((await gate(200, [check('OK'), check('FAIL')])).code, 1)
  assert.equal((await gate(200, [check('WARN')], { QS_FAIL_ON: 'warn' })).code, 1)
})

test('점검하지 못하면 통과시키지 않고 2', async () => {
  assert.equal((await gate(200, [])).code, 2)
  const rejected = await gate(401, { detail: '토큰이 맞지 않거나 폐기됐습니다.' })
  assert.equal(rejected.code, 2)
  assert.match(rejected.output, /401 토큰이/)
  assert.equal((await gate(200, [], { QS_API_TOKEN: '' })).code, 2)
})

test('다른 점검이 돌고 있으면 기다렸다가 다시 한다', async () => {
  const env = { QS_RETRY_SECONDS: '0' }
  assert.equal((await gate([409, 409, 200], [check('OK')], env)).code, 0)
  const busy = await gate(409, { detail: '다른 점검이 진행 중입니다.' }, env)
  assert.equal(busy.code, 2)
  assert.match(busy.output, /409 다른 점검/)
})

test('점검하지 않은 쿼리가 있으면 알린다', async () => {
  const result = await gate(200, [check('OK')], {}, { 'X-Unchecked-Queries': '3' })
  assert.equal(result.code, 0)
  assert.match(result.output, /기준이 없어 점검하지 않은 쿼리 3개/)
})

test('이름이나 이유의 줄바꿈이 CI 로그 명령이 되지 않는다', async () => {
  const hostile = { queryId: 1, queryName: 'a\n::add-mask::x', status: 'FAIL', reasons: ['b\r\n::error::y'] }
  const result = await gate(200, [hostile])
  assert.doesNotMatch(result.output, /^\s*::/m)
})

test('토큰 앞뒤의 공백은 버리고, 토큰이 아닌 값은 보내지 않는다', async () => {
  assert.equal((await gate(200, [check('OK')], { QS_API_TOKEN: ' qs_test\n' })).seen, 'POST /api/checks/run Bearer qs_test')
  const wrong = await gate(200, [check('OK')], { QS_API_TOKEN: 'password' })
  assert.equal(wrong.code, 2)
  assert.equal(wrong.seen, undefined)
})
