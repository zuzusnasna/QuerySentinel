import { expect, test } from '@playwright/test'

// backend의 MySqlContainers.PASSWORD와 같은 테스트용 값
const PASSWORD = 'test-password-1'

const SCHEMA = 'CREATE TABLE parcels (id BIGINT PRIMARY KEY, buyer_id BIGINT, state VARCHAR(20), '
  + 'KEY k1 (buyer_id), KEY k2 (buyer_id, state));\n'

test('로그인해 스키마 파일을 진단하고 결과를 확인한다', async ({ page }) => {
  await page.goto('/')
  await page.getByLabel('아이디').fill('admin')
  await page.getByLabel('비밀번호').fill(PASSWORD)
  await page.getByRole('button', { name: '로그인', exact: true }).click()

  await page.getByRole('navigation', { name: '주 메뉴' }).getByRole('link', { name: '진단' }).click()
  await page.getByLabel('진단할 파일').setInputFiles({ name: 'dump.sql', mimeType: 'application/sql', buffer: Buffer.from(SCHEMA) })

  await expect(page).toHaveURL(/\/diagnose\/\d+/)
  const fix = page.getByText('ALTER TABLE `parcels` ALTER INDEX `k1` INVISIBLE;')
  await expect(fix).toBeVisible()

  // 저장된 결과라 새로 고쳐도 그대로 보인다
  await page.reload()
  await expect(fix).toBeVisible()
})
