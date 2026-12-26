import { alert, api, applySample, expect, login, nav, note, test } from './helpers.js'

const RECENT = 'SELECT id, total_amount, created_at FROM orders WHERE user_id = ? ORDER BY created_at DESC LIMIT 20'
const BY_STATUS = 'SELECT id, total_amount FROM orders WHERE status = ? AND total_amount > ?'

async function register(page, name, sql, params) {
  await page.getByLabel('이름', { exact: true }).fill(name)
  await page.getByLabel('SQL (SELECT 하나)').fill(sql)
  await page.getByLabel('파라미터').fill(params)
  await page.getByRole('button', { name: '등록하고 기준 측정' }).click()
}

test('빈 대시보드에서 시작해 쿼리를 등록하고 잘못된 입력은 거절한다', async ({ page }) => {
  await login(page)
  await expect(page.getByRole('heading', { name: '느린 조회와 빠진 인덱스를 찾습니다' })).toBeVisible()
  await page.getByRole('link', { name: '쿼리 등록하기' }).click()

  await register(page, '지우기', 'DELETE FROM orders', '')
  await expect(alert(page)).toBeVisible()
  await register(page, '파라미터 오류', RECENT, '1234')
  await expect(alert(page)).toContainText('JSON 배열')
  await register(page, '없는 테이블', 'SELECT * FROM nothing_here', '')
  await expect(alert(page)).toContainText('nothing_here')

  await register(page, '회원별 최근 주문', RECENT, '[1234]\n[42]')
  await expect(note(page, '등록했습니다')).toBeVisible()
  await expect(page.getByRole('row').filter({ hasText: '회원별 최근 주문' })).toContainText('파라미터 2세트')
  await register(page, '회원별 최근 주문', RECENT, '[1]')
  await expect(alert(page)).toContainText('같은 이름')
  await register(page, '상태별 주문', BY_STATUS, '["PAID", 100]')
  await expect(page.getByRole('row').filter({ hasText: '상태별 주문' })).toBeVisible()
  await register(page, '주문 상세 항목', 'SELECT quantity, unit_price FROM order_items WHERE order_id = ?', '[5000]')
  await expect(page.getByRole('row').filter({ hasText: '주문 상세 항목' })).toBeVisible()
  await expect(page.getByRole('row').filter({ hasText: '상태별 주문' })).toBeVisible()
})

test('인덱스가 사라지면 실패로 판정하고, 알림 끄기·설정·수정안 검증·적용 확인까지 된다', async ({ page }) => {
  await login(page)
  await expect(page.getByRole('heading', { name: '점검을 시작하세요' })).toBeVisible()
  await page.getByRole('button', { name: '전체 다시 점검' }).click()
  await expect(page.getByRole('heading', { name: '느려진 쿼리가 없습니다' })).toBeVisible()

  applySample('drop-index')
  try {
    await page.getByRole('button', { name: '전체 다시 점검' }).click()
    await expect(page.getByRole('heading', { name: /느려졌습니다/ })).toBeVisible()
    await page.getByRole('button', { name: /^실패 \d/ }).or(page.getByRole('radio', { name: /^실패 \d/ })).click()
    await expect(page).toHaveURL(/state=fail/)
    await page.getByLabel('쿼리 이름 검색').fill('없는 이름')
    await expect(page.getByRole('heading', { name: '조건에 맞는 쿼리가 없습니다.' })).toBeVisible()
    await page.getByLabel('쿼리 이름 검색').fill('')
    await page.getByRole('link', { name: '원인과 수정안', exact: true }).click()

    await expect(page.getByRole('heading', { name: '느려진 과정' })).toBeVisible()
    await page.getByLabel('알림을 끌 기간').selectOption('3')
    await page.getByRole('button', { name: '알림 끄기' }).click()
    await expect(page.getByText(/까지 껐습니다/)).toBeVisible()
    await page.getByRole('button', { name: '알림 다시 켜기' }).click()
    await expect(page.getByRole('button', { name: '알림 끄기' })).toBeVisible()

    await page.getByLabel('담당자').fill('백엔드팀')
    await page.getByLabel('실패 기준 (ms)').fill('5000')
    await page.getByLabel('경고 기준 (ms)').fill('6000')
    await page.getByRole('button', { name: '저장' }).click()
    await expect(alert(page)).toBeVisible()
    await page.getByLabel('경고 기준 (ms)').fill('')
    await page.getByLabel('실패 기준 (ms)').fill('')
    await page.getByRole('button', { name: '저장' }).click()
    await expect(page.getByText('저장했습니다.')).toBeVisible()

    await page.getByRole('button', { name: /^(수정안 만들기|다시 분석)$/ }).click()
    const verify = page.getByRole('button', { name: '샌드박스에서 검증' }).first()
    await verify.click()
    await expect(page.getByRole('region', { name: '샌드박스 검증 결과' }).first()).toBeVisible({ timeout: 120_000 })
    await page.getByRole('button', { name: '리포트 복사' }).click()
    await expect(page.getByRole('button', { name: /복사됨|복사 실패/ })).toBeVisible()
  } finally {
    applySample('restore-index')
  }

  await page.getByRole('button', { name: '다시 점검' }).click()
  await expect(page.getByRole('heading', { name: '감시 중인 쿼리' })).toBeVisible()
  await page.getByRole('button', { name: /적용.*측정/ }).first().click()
  await expect(alert(page)).toHaveCount(0)
  page.once('dialog', (dialog) => dialog.dismiss())
  await page.getByRole('button', { name: '기준 다시 측정' }).click()
})

test('슬로우 쿼리 로그를 읽어 고른 쿼리를 등록한다', async ({ page }) => {
  const entry = (sql, seconds) => `# Time: 2026-12-22T01:02:03.000000Z\n# User@Host: app[app] @  [10.0.0.1]  Id:    11\n`
    + `# Query_time: ${seconds}  Lock_time: 0.000002 Rows_sent: 1  Rows_examined: 200000\nuse sample;\nSET timestamp=1766365323;\n${sql};\n`
  const log = entry("SELECT id FROM orders WHERE order_no = '20260012345'", 1.5) + entry("SELECT id FROM users WHERE email = 'kim@example.com'", 0.5)
    + entry('UPDATE orders SET status = 1', 0.2)

  await login(page)
  await nav(page).getByRole('link', { name: '쿼리 관리' }).click()
  await page.getByRole('link', { name: '슬로우 쿼리 로그에서 가져오세요' }).click()
  const file = page.getByLabel('로그 파일')
  await file.setInputFiles({ name: 'empty.log', mimeType: 'text/plain', buffer: Buffer.from('hello') })
  await page.getByRole('button', { name: '파일 읽기' }).click()
  await expect(alert(page)).toContainText('쿼리를 찾지 못했습니다')

  await file.setInputFiles({ name: 'slow.log', mimeType: 'text/plain', buffer: Buffer.from(log) })
  await page.getByRole('button', { name: '파일 읽기' }).click()
  await expect(page.getByText('1건 제외').first()).toBeVisible()
  await page.getByLabel('1번 쿼리 고르기').check()
  await page.getByLabel('이름', { exact: true }).fill('주문 번호 조회')
  for (const masked of await page.getByLabel(/번째 값/).all()) {
    if (!(await masked.inputValue())) await masked.fill('20260012345')
  }
  await page.getByRole('button', { name: /고른 쿼리 1개 등록/ }).click()
  await expect(note(page, '등록했습니다')).toBeVisible()
})

test('쿼리를 삭제하고, 없는 쿼리와 없는 화면은 안내한다', async ({ page }) => {
  await login(page)
  await nav(page).getByRole('link', { name: '쿼리 관리' }).click()
  page.on('dialog', (dialog) => dialog.accept())
  await page.getByRole('button', { name: '상태별 주문 삭제' }).click()
  await expect(page.getByRole('button', { name: '상태별 주문 삭제' })).toHaveCount(0)
  expect((await api(page, 'GET', '/queries')).body.map(({ name }) => name)).not.toContain('상태별 주문')

  await page.goto('/queries/999999')
  await expect(alert(page)).toContainText('찾을 수 없습니다')
  await page.goto('/nowhere')
  await expect(page.getByRole('heading', { name: '없는 화면입니다.' })).toBeVisible()
})
