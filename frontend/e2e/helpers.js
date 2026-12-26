import { execFileSync } from 'node:child_process'
import { readFileSync } from 'node:fs'
import { expect, test as base } from '@playwright/test'

// backend의 MySqlContainers.PASSWORD와 같은 테스트용 값
export const PASSWORD = 'test-password-1'
export const NEW_PASSWORD = 'test-password-2'

/** 화면에서 난 예외, 콘솔 오류, 5xx 응답이 하나라도 있으면 그 검사는 실패다. */
export const test = base.extend({
  problems: [async ({ context }, use) => {
    const problems = []
    const watch = (page) => {
      page.on('pageerror', (error) => problems.push(`예외: ${error.message}`))
      page.on('console', (message) => {
        // 4xx는 화면이 안내하는 정상 흐름이다
        if (message.type() === 'error' && !message.text().startsWith('Failed to load resource')) problems.push(`콘솔: ${message.text()}`)
      })
      page.on('response', (response) => {
        if (response.status() >= 500) problems.push(`${response.status()} ${response.url()}`)
      })
    }
    context.on('page', watch)
    context.pages().forEach(watch)
    await use(problems)
    expect(problems).toEqual([])
  }, { auto: true }],
})

export { expect }

// Astryx가 화면 낭독용으로 두는 빈 영역은 뺀다
export const alert = (page) => page.locator('[role=alert]:not([data-astryx-live-region])')
export const note = (page, text) => page.locator('[role=status]:not([data-astryx-live-region])').filter({ hasText: text })

export async function login(page, username = 'admin', password = PASSWORD) {
  await page.goto('/')
  await page.getByLabel('아이디').fill(username)
  await page.getByLabel('비밀번호').fill(password)
  await page.getByRole('button', { name: '로그인', exact: true }).click()
  await expect(page.getByRole('button', { name: '로그아웃' })).toBeVisible()
}

export const nav = (page) => page.getByRole('navigation', { name: '주 메뉴' })

/** 로그인한 화면의 쿠키로 API를 부른다. 화면을 거치지 않고 준비하거나 권한을 확인할 때만 쓴다. */
export async function api(page, method, path, data) {
  const token = (await page.context().cookies()).find(({ name }) => name === 'XSRF-TOKEN')?.value
  const response = await page.request.fetch(`/api${path}`, { method, data, headers: token ? { 'X-XSRF-TOKEN': token } : {} })
  const text = await response.text()
  return { status: response.status(), body: text ? JSON.parse(text) : null }
}

/** 계정을 만들고 임시 비밀번호를 바꿔 바로 쓸 수 있게 한다. 이미 있으면 그대로 둔다. */
export async function ensureUser(browser, username, role, teamId) {
  const admin = await browser.newContext()
  const adminPage = await admin.newPage()
  await login(adminPage)
  const created = await api(adminPage, 'POST', '/users', { username, password: PASSWORD, role, teamId })
  await admin.close()
  if (created.status === 409) return
  expect(created.status).toBe(201)
  const own = await browser.newContext()
  const page = await own.newPage()
  await login(page, username)
  expect((await api(page, 'POST', '/account/password', { current: PASSWORD, next: NEW_PASSWORD })).status).toBeLessThan(300)
  await own.close()
}

export const sandbox = () => JSON.parse(readFileSync('../backend/build/e2e-sandbox.json', 'utf8'))

/** sample-app의 drop-index, restore-index를 실제 사용법대로 실행한다. */
export const applySample = (name) => execFileSync('docker', ['exec', sandbox().container, 'sh', '/sample-app/apply.sh', name])
