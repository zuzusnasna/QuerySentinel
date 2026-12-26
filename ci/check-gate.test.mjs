// node --test ci/check-gate.test.mjs
import assert from 'node:assert/strict'
import { execFile } from 'node:child_process'
import { createServer } from 'node:http'
import { join } from 'node:path'
import { test } from 'node:test'

const script = join(import.meta.dirname, 'check-gate.mjs')
const check = (status) => ({ queryId: 1, queryName: '주문', status, reasons: ['느려졌습니다'] })

async function gate(status, body, env = {}) {
  let seen
  const server = createServer((request, response) => {
    seen = `${request.method} ${request.url} ${request.headers.authorization}`
    response.writeHead(status).end(JSON.stringify(body))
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
