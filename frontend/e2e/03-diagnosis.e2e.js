import { crc32 } from 'node:zlib'
import { alert, expect, login, nav, test } from './helpers.js'

/** 압축하지 않은 zip. 검사에 쓸 파일 몇 개를 담는 데 의존성을 들이지 않는다. */
function zip(files) {
  const locals = []
  const central = []
  let offset = 0
  for (const [name, text] of Object.entries(files)) {
    const path = Buffer.from(name)
    const data = Buffer.from(text)
    const local = Buffer.alloc(30)
    local.writeUInt32LE(0x04034b50, 0)
    local.writeUInt16LE(20, 4)
    local.writeUInt32LE(crc32(data), 14)
    local.writeUInt32LE(data.length, 18)
    local.writeUInt32LE(data.length, 22)
    local.writeUInt16LE(path.length, 26)
    const entry = Buffer.alloc(46)
    entry.writeUInt32LE(0x02014b50, 0)
    entry.writeUInt16LE(20, 4)
    entry.writeUInt16LE(20, 6)
    local.copy(entry, 16, 14, 26)
    entry.writeUInt16LE(path.length, 28)
    entry.writeUInt32LE(offset, 42)
    locals.push(local, path, data)
    central.push(entry, path)
    offset += 30 + path.length + data.length
  }
  const directory = Buffer.concat(central)
  const end = Buffer.alloc(22)
  end.writeUInt32LE(0x06054b50, 0)
  end.writeUInt16LE(Object.keys(files).length, 8)
  end.writeUInt16LE(Object.keys(files).length, 10)
  end.writeUInt32LE(directory.length, 12)
  end.writeUInt32LE(offset, 16)
  return Buffer.concat([...locals, directory, end])
}

const PROJECT = {
  'db/schema.sql': 'CREATE TABLE parcels (id BIGINT PRIMARY KEY, buyer_id BIGINT, state VARCHAR(20), memo VARCHAR(100));\n',
  'src/ParcelMapper.xml': '<?xml version="1.0"?><mapper namespace="m"><select id="byBuyer">SELECT id FROM parcels WHERE buyer_id = #{buyer}</select>'
    + '<select id="byMemo">SELECT id FROM parcels WHERE memo LIKE CONCAT(\'%\', #{memo})</select></mapper>\n',
  'rowcounts.csv': 'parcels,500000\n',
}

const upload = (page, name, buffer) => page.getByLabel('진단할 파일').setInputFiles({ name, mimeType: 'application/octet-stream', buffer })

test('zip을 올려 진단하고 심각도·테이블로 거른 상태가 주소에 남는다', async ({ page }) => {
  await login(page)
  await nav(page).getByRole('link', { name: '진단' }).click()
  await upload(page, 'notes.txt', Buffer.from('x'))
  await expect(alert(page)).toContainText('.zip이나 .sql')
  await upload(page, 'broken.zip', Buffer.from('not a zip'))
  await expect(alert(page)).toBeVisible()

  await upload(page, 'project.zip', zip(PROJECT))
  await expect(page).toHaveURL(/\/diagnose\/\d+/)
  await expect(page.getByRole('heading', { name: /찾은 문제 \d+개/ })).toBeVisible()
  await expect(page.getByRole('button', { name: /감시 쿼리로 등록|샌드박스에서 측정/ })).toHaveCount(0)
  await page.getByLabel('테이블로 거르기').selectOption('parcels')
  await expect(page).toHaveURL(/table=parcels/)
  await page.getByRole('button', { name: /^참고 \d/ }).or(page.getByRole('radio', { name: /^참고 \d/ })).click()
  await expect(page).toHaveURL(/severity=LOW/)
  await page.reload()
  await expect(page.getByLabel('테이블로 거르기')).toHaveValue('parcels')
  await page.getByRole('link', { name: '진단 목록으로 돌아가기' }).click()
  await expect(page.getByRole('link', { name: 'project.zip' })).toBeVisible()
})

test('연결된 DB를 진단하고 문제를 골라 샌드박스에서 잰다', async ({ page }) => {
  await login(page)
  await nav(page).getByRole('link', { name: '진단' }).click()
  await page.getByRole('button', { name: 'DB 진단하기' }).click()
  await expect(page).toHaveURL(/\/diagnose\/\d+/)
  await expect(page.getByText('연결된 DB의 실제 인덱스와 행 수로 판단했습니다.')).toBeVisible()
  const trial = page.getByRole('button', { name: '샌드박스에서 측정하기' })
  const rows = page.locator('ol.findings > li > button')
  for (let index = 0; index < await rows.count() && !(await trial.count()); index++) {
    await rows.nth(index).click()
  }
  await trial.click()
  await expect(page.getByRole('region', { name: '샌드박스 실측' })).toBeVisible({ timeout: 120_000 })
  await nav(page).getByRole('link', { name: '대시보드' }).click()
  await page.getByRole('link', { name: '최근 진단 전체 보기' }).click()
  await expect(page).toHaveURL(/\/diagnose\/\d+/)
})

test('인덱스 점검에서 중복 인덱스를 보이고 시험 화면으로 넘어간다', async ({ page }) => {
  await login(page)
  await nav(page).getByRole('link', { name: '인덱스 점검' }).click()
  await expect(page.getByRole('heading', { name: /중복 인덱스/, level: 1 })).toBeVisible()
  await expect(page.getByRole('heading', { name: '사용 통계로 본 인덱스' })).toBeVisible()
  await expect(page.getByRole('heading', { name: '테이블별 인덱스' })).toBeVisible()
  await page.getByRole('link', { name: '샌드박스에서 먼저 시험하기' }).first().click()
  await expect(page).toHaveURL(/\/simulate\?ddl=/)
  await expect(page.getByLabel('시험할 DDL')).toHaveValue(/ALTER TABLE/)
  await page.getByRole('button', { name: '영향 시험하기' }).click()
  await expect(page.locator('details.experiment').first()).toContainText('ALTER TABLE', { timeout: 120_000 })
})

test('스키마 변경과 데이터 증가를 미리 시험한다', async ({ page }) => {
  await login(page)
  await nav(page).getByRole('link', { name: '미리 시험하기' }).click()
  await page.getByLabel('시험할 DDL').fill('DROP TABLE orders')
  await page.getByRole('button', { name: '영향 시험하기' }).click()
  await expect(alert(page)).toBeVisible()
  await page.getByLabel('시험할 DDL').fill('ALTER TABLE orders DROP INDEX idx_orders_user_created')
  await page.getByRole('button', { name: '영향 시험하기' }).click()
  await expect(page.locator('details.experiment').first()).toContainText('느려짐', { timeout: 120_000 })

  await page.getByRole('button', { name: '데이터 증가' }).or(page.getByRole('radio', { name: '데이터 증가' })).click()
  await expect(page).toHaveURL(/kind=GROWTH/)
  await page.getByLabel('데이터를 몇 배로').fill('2')
  await page.getByRole('button', { name: '늘려서 측정하기' }).click()
  await expect(page.locator('details.experiment').first()).toContainText('데이터 2배', { timeout: 150_000 })
})
