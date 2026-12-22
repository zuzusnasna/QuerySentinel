import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import { renderApp, session } from './renderApp.jsx'

const place = { source: 'src/OrderMapper.xml', line: 12, sql: 'SELECT id FROM orders WHERE user_id = ?', stats: null }
const finding = (overrides) => ({
  severity: 'HIGH', code: 'MISSING_INDEX', title: '조건에 맞는 인덱스가 없습니다', table: 'orders', reason: '전체를 읽습니다.', fix: '인덱스를 추가합니다.',
  ddl: 'CREATE INDEX `idx_a` ON `orders` (`user_id`)', rewrittenSql: null, places: [place], placeCount: 1, ...overrides,
})
const diagnosis = (report) => ({
  id: 5, name: 'shop.zip', createdAt: '2026-12-22T10:00:00', createdBy: 'kim',
  report: {
    kind: 'PROJECT', basis: 'DATABASE', files: 12, tables: 3, queries: 7, unsupported: 0, notes: [],
    findings: [finding(), finding({ severity: 'LOW', code: 'NO_PRIMARY_KEY', title: '기본 키가 없습니다', table: 'logs', ddl: null, places: [], placeCount: 0 })],
    ...report,
  },
})

describe('진단', () => {
  it('프로젝트 파일을 올리면 결과 화면으로 간다', async () => {
    const calls = renderApp('/diagnose', {
      'GET /diagnoses': [],
      'POST /diagnoses/project?name=shop.zip': diagnosis(),
      'GET /diagnoses/5': diagnosis(),
    })
    const file = new File(['zip'], 'shop.zip')
    await userEvent.upload(await screen.findByLabelText('진단할 파일'), file)
    expect(await screen.findByRole('heading', { name: '먼저 고칠 문제가 1건 있습니다' })).toBeTruthy()
    expect(calls.find(([key]) => key.startsWith('POST'))[1]).toBe(file)
  })

  it('너무 큰 파일은 보내지 않고 이유를 알린다', async () => {
    const calls = renderApp('/diagnose', { 'GET /diagnoses': [] })
    const file = new File(['x'], 'big.zip')
    Object.defineProperty(file, 'size', { value: 51 * 1024 * 1024 })
    await userEvent.upload(await screen.findByLabelText('진단할 파일'), file)
    expect((await screen.findByRole('alert')).textContent).toContain('50MB')
    expect(calls.some(([key]) => key.startsWith('POST'))).toBe(false)
  })

  it('DB 진단이 실패하면 서버가 준 이유를 보여준다', async () => {
    renderApp('/diagnose', { 'GET /diagnoses': [], 'POST /diagnoses/database': [409, { detail: '대상 DB에 연결하지 못했습니다.' }] })
    await userEvent.click(await screen.findByRole('button', { name: 'DB 진단하기' }))
    expect((await screen.findByRole('alert')).textContent).toContain('대상 DB에 연결하지 못했습니다.')
  })

  it('보기 권한이면 지난 결과만 보여준다', async () => {
    renderApp('/diagnose', {
      'GET /session': session('VIEWER'),
      'GET /diagnoses': [{ id: 5, name: 'shop.zip', createdAt: '2026-12-22T10:00:00', createdBy: 'lee', queries: 7, high: 2, medium: 0, low: 1 }],
    })
    expect(await screen.findByText('심각 2, 참고 1')).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'DB 진단하기' })).toBeNull()
    expect(screen.queryByLabelText('진단할 파일')).toBeNull()
  })

  it('심각도와 테이블로 거르고, 시험과 등록으로 이어 준다', async () => {
    renderApp('/diagnose/5', { 'GET /diagnoses/5': diagnosis() })
    expect((await screen.findByRole('link', { name: '적용하기 전에 샌드박스에서 시험하기' })).getAttribute('href')).toContain('/simulate?ddl=CREATE%20INDEX')
    expect(screen.getByRole('link', { name: '감시 쿼리로 등록하기' }).getAttribute('href')).toContain('/queries?sql=SELECT%20id')
    expect(screen.getByText('src/OrderMapper.xml:12')).toBeTruthy()

    await userEvent.click(screen.getByRole('button', { name: '참고 1' }))
    expect(screen.queryByText('조건에 맞는 인덱스가 없습니다')).toBeNull()
    expect(screen.getByText('기본 키가 없습니다')).toBeTruthy()
    await userEvent.click(screen.getByRole('button', { name: '전체 2' }))
    await userEvent.click(screen.getByRole('button', { name: /^orders만 보기/ }))
    await waitFor(() => expect(screen.queryByText('기본 키가 없습니다')).toBeNull())
  })

  it('연결된 DB와 무관한 프로젝트면 시험과 등록 링크를 숨긴다', async () => {
    renderApp('/diagnose/5', { 'GET /diagnoses/5': diagnosis({ basis: 'PROJECT' }) })
    expect(await screen.findByText('src/OrderMapper.xml:12')).toBeTruthy()
    expect(screen.queryByRole('link', { name: /샌드박스에서 시험/ })).toBeNull()
    expect(screen.queryByRole('link', { name: '감시 쿼리로 등록하기' })).toBeNull()
  })

  it('대시보드에 최근 진단의 문제를 보여준다', async () => {
    renderApp('/', {
      'GET /dashboard/summary': { ok: 0, warn: 0, fail: 0, unchecked: 1, queries: [{ id: 1, name: '주문', state: 'NOT_CHECKED', reasons: [], checkedAt: null, baselineMs: 1, history: [] }] },
      'GET /diagnoses': [{ id: 5, name: 'shop.zip', createdAt: '2026-12-22T10:00:00', high: 1, medium: 0, low: 1 }],
      'GET /diagnoses/5': diagnosis(),
    })
    const card = (await screen.findByRole('heading', { name: '최근 진단에서 찾은 문제' })).closest('section')
    expect(await within(card).findByText('기본 키가 없습니다')).toBeTruthy()
    expect(within(card).getByRole('link', { name: '결과 보기' }).getAttribute('href')).toBe('/diagnose/5')
  })
})
