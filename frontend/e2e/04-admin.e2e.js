import { execFile } from 'node:child_process'
import { promisify } from 'node:util'
import { alert, api, expect, login, nav, note, sandbox, test } from './helpers.js'

test('팀을 만들고 이름을 바꾸고 DB를 연결한다', async ({ page }) => {
  await login(page)
  await nav(page).getByRole('link', { name: '팀' }).click()
  await page.getByLabel('새 팀 이름').fill('결제')
  await page.getByRole('button', { name: '팀 만들기' }).click()
  await expect(note(page, '결제 팀을 만들었습니다')).toBeVisible()
  await page.getByRole('button', { name: '결제 이름 변경' }).click()
  await page.getByLabel('결제의 새 이름').fill('정산')
  await page.getByRole('button', { name: '이름 바꾸기' }).click()
  await expect(page.getByText('팀 이름을 바꿨습니다.')).toBeVisible()

  const { host, port } = sandbox()
  await page.getByRole('button', { name: '정산 DB 연결' }).click()
  await page.getByLabel('호스트').fill(host)
  await page.getByLabel('포트').fill(String(port))
  await page.getByLabel('스키마').fill('sample')
  // 시험 컨테이너의 인증서는 스스로 만든 것이라 확인을 끈다
  await page.getByLabel('서버 인증서를 확인하지 않음 (시험용)').check()
  await page.getByLabel('대상 DB 아이디').fill('qs_target')
  await page.getByLabel('대상 DB 비밀번호').fill('wrong')
  await page.getByLabel('샌드박스 DB 아이디').fill('qs_sandbox')
  await page.getByLabel('샌드박스 DB 비밀번호').fill('sandbox')
  await page.getByRole('button', { name: '접속해 보고 저장' }).click()
  await expect(alert(page)).toBeVisible()
  await page.getByLabel('대상 DB 비밀번호').fill("target'pw")
  await page.getByRole('button', { name: '접속해 보고 저장' }).click()
  await expect(page.getByText('정산의 DB를 연결했습니다.')).toBeVisible()
  await expect(page.getByRole('row').filter({ hasText: '정산' })).toContainText(`${host}:${port}/sample`)

  await page.getByRole('button', { name: '정산 알림 설정' }).click()
  await page.getByLabel('정산의 웹훅 주소').fill('https://localhost:1/hook')
  await page.getByRole('button', { name: '알림 저장' }).click()
  await expect(page.getByText('정산 팀의 알림을 켰습니다.')).toBeVisible()
  await page.getByRole('button', { name: '정산 시험 알림 보내기' }).click()
  await expect(alert(page)).toBeVisible()
  await page.getByRole('button', { name: '정산 알림 설정' }).click()
  await page.getByRole('button', { name: '알림 끄기' }).click()
  await expect(page.getByText('정산 팀의 알림을 껐습니다.')).toBeVisible()

  const llm = page.getByRole('switch', { name: /로컬 LLM/ })
  await expect(llm).toHaveAttribute('aria-checked', 'false')
  await llm.click()
  await expect(llm).toHaveAttribute('aria-checked', 'true')
  await llm.click()
  await expect(llm).toHaveAttribute('aria-checked', 'false')
})

test('API 토큰을 발급해 CI 게이트를 돌리고, 폐기하면 막힌다', async ({ page }) => {
  await login(page)
  await nav(page).getByRole('link', { name: 'API 토큰' }).click()
  await page.getByLabel('이름 (어디에서 쓰는지)').fill('e2e-ci')
  await page.getByRole('button', { name: '토큰 발급' }).click()
  const token = await page.locator('[role=status] code').innerText()
  expect(token).toMatch(/^qs_/)

  const gate = (env) => promisify(execFile)(process.execPath, ['../ci/check-gate.mjs'],
    { env: { ...process.env, QS_URL: 'http://localhost:8091', QS_API_TOKEN: token, ...env } })
    .then(({ stdout }) => ({ code: 0, output: stdout }), (error) => ({ code: error.code, output: `${error.stdout}${error.stderr}` }))

  const passed = await gate()
  expect(passed.output).toContain('개 점검')
  expect([0, 1]).toContain(passed.code)
  expect((await gate({ QS_FAIL_ON: 'nope' })).code).toBe(2)
  // 토큰으로는 점검 실행 말고 아무것도 못 한다
  const read = await fetch('http://localhost:8091/api/queries', { headers: { Authorization: `Bearer ${token}` } })
  expect(read.status).toBe(403)

  page.on('dialog', (dialog) => dialog.accept())
  await page.getByRole('button', { name: 'e2e-ci 폐기' }).click()
  await expect(page.getByRole('row').filter({ hasText: 'e2e-ci' })).toContainText('폐기')
  const blocked = await gate()
  expect(blocked.code).toBe(2)
  expect(blocked.output).toContain('401')
})

test('작업 기록에 한 일이 남고 아이디로 찾는다', async ({ page }) => {
  await login(page)
  await nav(page).getByRole('link', { name: '작업 기록' }).click()
  await expect(page.getByRole('cell', { name: 'API 토큰 폐기' }).first()).toBeVisible()
  await expect(page.locator('body')).not.toContainText(/(GET|POST|PUT|DELETE) \/api\//)
  await page.getByLabel('아이디로 찾기').fill('없는아이디')
  await page.getByRole('button', { name: '찾기' }).click()
  await expect(page.getByRole('heading', { name: '기록이 없습니다.' })).toBeVisible()
  await page.getByLabel('아이디로 찾기').fill('admin')
  await page.getByRole('button', { name: '찾기' }).click()
  await expect(page.getByRole('cell', { name: '로그인', exact: true }).first()).toBeVisible()
  const log = JSON.stringify((await api(page, 'GET', '/audit?username=')).body)
  expect(log).not.toContain('test-password')
  expect(log).not.toContain("target'pw")
})
