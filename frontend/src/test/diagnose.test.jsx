import { screen, within } from '@testing-library/react'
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
    expect(await screen.findByRole('heading', { name: '찾은 문제 2개' })).toBeTruthy()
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

  it('문제를 골라 자세히 보고, 심각도와 테이블로 거른다', async () => {
    renderApp('/diagnose/5', { 'GET /diagnoses/5': diagnosis() })
    expect(await screen.findByRole('heading', { name: '조건에 맞는 인덱스가 없습니다' })).toBeTruthy()
    expect(within(screen.getByRole('article')).getByText('src/OrderMapper.xml:12')).toBeTruthy()
    expect(screen.getByRole('link', { name: '감시 쿼리로 등록하기' }).getAttribute('href')).toContain('/queries?sql=SELECT%20id')

    await userEvent.click(screen.getByRole('button', { name: /^참고, logs|기본 키가 없습니다/ }))
    expect(screen.getByRole('heading', { name: '기본 키가 없습니다' })).toBeTruthy()
    await userEvent.click(screen.getByRole('button', { name: '심각 1' }))
    expect(screen.queryByText('기본 키가 없습니다')).toBeNull()
    await userEvent.click(screen.getByRole('button', { name: '전체 2' }))
    await userEvent.selectOptions(screen.getByLabelText('테이블로 거르기'), 'logs')
    expect(screen.getByRole('heading', { name: '기본 키가 없습니다' })).toBeTruthy()
    expect(screen.queryByText('조건에 맞는 인덱스가 없습니다')).toBeNull()
  })

  it('실행 통계가 없으면 테이블 크기로 추정한 것임을 밝힌다', async () => {
    renderApp('/diagnose/5', { 'GET /diagnoses/5': diagnosis({ findings: [finding({ tableRows: 200000 })] }) })
    expect(await screen.findByText('약 200,000행')).toBeTruthy()
    expect(screen.getByText('테이블 크기로 추정')).toBeTruthy()
  })

  it('고칠 SQL을 그 자리에서 샌드박스에 시험한다', async () => {
    let polls = 0
    const done = { id: 3, status: 'DONE', notes: [], impacts: [{ queryId: 1, name: '회원 주문', status: 'OK', beforeMs: 50, afterMs: 0.2, beforeRows: 200000, afterRows: 10 }] }
    const calls = renderApp('/diagnose/5', {
      'GET /diagnoses/5': diagnosis(),
      'POST /experiments/ddl': [202, { id: 3, status: 'PENDING' }],
      'GET /experiments?kind=DDL': () => { polls += 1; return [polls === 1 ? { id: 3, status: 'RUNNING' } : done] },
    })
    await userEvent.click(await screen.findByRole('button', { name: '샌드박스에서 측정하기' }))
    const result = await screen.findByRole('region', { name: '샌드박스 실측' }, { timeout: 3000 })
    expect(within(result).getByText('0.20 ms')).toBeTruthy()
    expect(within(result).getByText('200,000')).toBeTruthy()
    expect(calls).toContainEqual(['POST /experiments/ddl', { ddl: finding().ddl }])
  })

  it('연결된 DB와 무관한 프로젝트면 시험과 등록 링크를 숨긴다', async () => {
    renderApp('/diagnose/5', { 'GET /diagnoses/5': diagnosis({ basis: 'PROJECT' }) })
    expect(within(await screen.findByRole('article')).getByText('src/OrderMapper.xml:12')).toBeTruthy()
    expect(screen.queryByRole('button', { name: /샌드박스/ })).toBeNull()
    expect(screen.queryByRole('link', { name: '감시 쿼리로 등록하기' })).toBeNull()
  })

  it('대시보드에서 느려진 쿼리와 진단의 심각한 문제만 우선 처리할 문제으로 모은다', async () => {
    renderApp('/', {
      'GET /dashboard/summary': {
        ok: 0, warn: 0, fail: 1, unchecked: 0,
        queries: [{ id: 1, name: '주문', state: 'FAIL', timeRatio: 250, rowsRatio: 1, reasons: [], checkedAt: '2026-12-22T10:01:00', baselineMs: 0.2, history: [{ status: 'FAIL', execTimeMs: 50, rowsExamined: 1, checkedAt: '2026-12-22T10:01:00' }] }],
        fixes: [{ queryId: 1, name: '주문', beforeMs: 100, afterMs: 1, appliedAt: '2026-12-22T10:00:00' }],
      },
      'GET /diagnoses': [{ id: 5, name: 'shop.zip', createdAt: '2026-12-22T10:00:00', high: 1, medium: 0, low: 1 }],
      'GET /diagnoses/5': diagnosis(),
    })
    const todo = (await screen.findByRole('heading', { name: '우선 처리할 문제' })).closest('section')
    expect(within(todo).getByRole('link', { name: '주문 고치기' }).getAttribute('href')).toBe('/queries/1')
    expect((await within(todo).findByRole('link', { name: '조건에 맞는 인덱스가 없습니다' })).getAttribute('href')).toBe('/diagnose/5?f=0')
    expect(within(todo).queryByText('기본 키가 없습니다')).toBeNull()
    expect(screen.getByText('100.0 ms → 1.00 ms')).toBeTruthy()
  })
})
