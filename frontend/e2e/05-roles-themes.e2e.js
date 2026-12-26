import { alert, api, ensureUser, expect, login, nav, NEW_PASSWORD, test } from './helpers.js'

const COMMON = ['대시보드', '진단', '쿼리 관리', '인덱스 점검', '미리 시험하기']
const MANAGER = ['계정', '작업 기록', 'API 토큰']

test.beforeAll(async ({ browser }) => {
  await ensureUser(browser, 'viewer1', 'VIEWER')
  await ensureUser(browser, 'editor1', 'EDITOR')
  await ensureUser(browser, 'manager1', 'ADMIN')
})

for (const [username, menu] of [['viewer1', COMMON], ['editor1', COMMON], ['manager1', [...COMMON, ...MANAGER]]]) {
  test(`${username}에게는 권한에 맞는 메뉴와 화면만 열린다`, async ({ page }) => {
    await login(page, username, NEW_PASSWORD)
    await expect(nav(page).getByRole('link')).toHaveText(menu)
    for (const path of ['/users', '/audit', '/tokens', '/teams']) {
      await page.goto(path)
      const allowed = username === 'manager1' && path !== '/teams'
      await expect(page.getByRole('heading', { name: '없는 화면입니다.' })).toHaveCount(allowed ? 0 : 1)
    }
    const manage = username === 'manager1' ? 200 : 403
    for (const path of ['/users', '/audit', '/tokens']) expect((await api(page, 'GET', path)).status, path).toBe(manage)
    expect((await api(page, 'GET', '/teams')).status).toBe(403)
    expect((await api(page, 'PUT', '/llm', { enabled: true })).status).toBe(403)
    expect((await api(page, 'POST', '/checks/run')).status).toBe(username === 'viewer1' ? 403 : 200)
  })
}

test('보기 권한은 바꾸는 버튼을 볼 수 없다', async ({ page }) => {
  await login(page, 'viewer1', NEW_PASSWORD)
  await expect(page.getByRole('button', { name: '전체 다시 점검' })).toHaveCount(0)
  await page.goto('/queries')
  await expect(page.getByRole('heading', { name: '감시 중인 쿼리' })).toBeVisible()
  await expect(page.getByRole('button', { name: /삭제|등록/ })).toHaveCount(0)
  await page.goto('/queries/import')
  await expect(page.getByRole('heading', { name: '쿼리를 등록할 권한이 없습니다.' })).toBeVisible()
  await page.locator('a', { hasText: '쿼리 관리로 가기' }).click()
  await page.getByRole('link', { name: '회원별 최근 주문' }).click()
  await expect(page.getByRole('heading', { name: '수정안', exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: /점검|측정|분석|검증|알림|저장|수정안 만들기/ })).toHaveCount(0)
  await expect(page.getByRole('switch', { name: /로컬 LLM/ })).toBeDisabled()
  await page.goto('/diagnose')
  await expect(page.getByText('보기 권한이라 지난 진단 결과만')).toBeVisible()
  await page.goto('/simulate')
  await expect(page.getByText('보기 권한이라 지난 시험 결과만')).toBeVisible()
  await page.goto('/indexes')
  await expect(page.getByRole('button', { name: '샌드박스에서 실측' })).toHaveCount(0)
  await page.goto('/account')
  await expect(page.getByText('보기 권한.')).toBeVisible()
})

test('DB를 연결하지 않은 팀은 할 일을 안내하고 다른 팀의 것은 보이지 않는다', async ({ page, browser }) => {
  await login(page)
  const team = await api(page, 'POST', '/teams', { name: '빈 팀' })
  expect(team.status).toBe(201)
  await ensureUser(browser, 'lonely1', 'ADMIN', team.body.id)
  const id = (await api(page, 'GET', '/queries')).body[0].id
  await page.getByRole('button', { name: '로그아웃' }).click()

  await login(page, 'lonely1', NEW_PASSWORD)
  await expect(page.getByText('이 팀에 연결된 DB가 없습니다.')).toBeVisible()
  await expect(page.getByText('팀 DB 연결 전')).toBeVisible()
  for (const path of ['/queries', '/diagnose', '/simulate', '/tokens', '/audit', '/users']) {
    await page.goto(path)
    await expect(page.getByRole('heading').first()).toBeVisible()
    await page.waitForLoadState('networkidle')
    await expect(alert(page), path).toHaveCount(0)
  }
  await page.goto('/diagnose')
  await expect(page.getByRole('button', { name: 'DB 진단하기' })).toBeDisabled()
  await page.goto('/queries')
  await expect(page.getByRole('button', { name: '등록하고 기준 측정' })).toBeDisabled()
  await page.goto('/queries/import')
  await expect(page.getByRole('button', { name: '파일 읽기' })).toBeDisabled()
  await page.goto('/simulate')
  await expect(page.getByText('DB를 연결하면 시험할 수 있습니다.')).toBeVisible()
  await page.goto(`/queries/${id}`)
  await expect(alert(page)).toBeVisible()
  expect((await api(page, 'GET', `/queries/${id}`)).status).toBe(404)
  await page.goto('/indexes')
  await expect(page.getByRole('heading', { name: '연결된 DB가 없어 인덱스를 점검할 수 없습니다.' })).toBeVisible()
  await expect(alert(page)).toHaveCount(0)
  await page.screenshot({ path: 'test-results/shots/nodb-indexes.png' })
})

test('화면 모드 셋을 고르면 새로 고쳐도 남는다', async ({ page }) => {
  await login(page)
  const modes = page.getByRole('group', { name: '화면 모드' })
  const backgrounds = []
  for (const name of ['라이트', '다크', '초록']) {
    await modes.getByRole('button', { name }).click()
    await page.reload()
    await expect(modes.getByRole('button', { name })).toHaveAttribute('aria-pressed', 'true')
    await page.waitForLoadState('networkidle')
    await page.screenshot({ path: `test-results/shots/theme-${name}.png` })
    backgrounds.push(await page.evaluate(() => `${getComputedStyle(document.body).backgroundColor} ${getComputedStyle(document.body).color}`))
  }
  expect(new Set(backgrounds).size).toBe(3)
})

for (const width of [375, 768]) {
  test(`폭 ${width}px에서 화면이 옆으로 넘치지 않는다`, async ({ page }) => {
    await page.setViewportSize({ width, height: 800 })
    await login(page)
    const queries = (await api(page, 'GET', '/queries')).body
    const diagnoses = (await api(page, 'GET', '/diagnoses')).body
    const paths = ['/', '/diagnose', ...diagnoses.map(({ id }) => `/diagnose/${id}`), '/queries', '/queries/import',
      ...queries.map(({ id }) => `/queries/${id}`), '/indexes', '/simulate', '/simulate?kind=GROWTH', '/users', '/audit', '/tokens', '/teams', '/account']
    const wide = []
    for (const path of paths) {
      await page.goto(path)
      await page.waitForLoadState('networkidle')
      const over = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)
      if (over > 0) {
        const culprits = await page.evaluate(() => [...document.querySelectorAll('main *, header *')]
          .filter((element) => element.getBoundingClientRect().right > document.documentElement.clientWidth + 1)
          .slice(0, 4).map((element) => `${element.tagName}.${element.className}`))
        wide.push(`${path} +${over}px ${culprits.join(' | ')}`)
      }
      // 표가 자기 안에서 옆으로 밀려도 문서는 넘치지 않는다. 실행 계획의 칸은 따로 본다
      const cut = await page.evaluate(() => {
        document.querySelectorAll('details').forEach((details) => { details.open = true })
        return [...document.querySelectorAll('table.plan td')]
          .filter((cell) => cell.getBoundingClientRect().right > document.documentElement.clientWidth || cell.scrollWidth > cell.clientWidth + 1)
          .map((cell) => cell.textContent)
      })
      if (cut.length) wide.push(`${path} 잘린 실행 계획: ${cut.slice(0, 4).join(' | ')}`)
      // 눈으로 확인할 수 있게 남긴다
      await page.screenshot({ path: `test-results/shots/${width}${path.replace(/[/?=]/g, '_')}.png`, fullPage: true })
    }
    expect(wide).toEqual([])
  })
}
