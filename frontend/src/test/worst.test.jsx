import { screen, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { renderApp } from './renderApp.jsx'

describe('대시보드의 가장 느려진 쿼리', () => {
  it('SQL, 실행 계획, 수정 SQL을 함께 보여준다', async () => {
    const plan = [{ table: 'orders', accessType: 'ALL', key: null, rows: 200000, extra: 'Using where' }]
    renderApp('/', {
      'GET /dashboard/summary': {
        ok: 0, warn: 0, fail: 1, unchecked: 0,
        queries: [{ id: 2, name: '느린 쿼리', state: 'FAIL', timeRatio: 3, rowsRatio: 1, reasons: ['느려짐'], checkedAt: null, baselineMs: 1, history: [] }],
      },
      'GET /queries/2/comparison': { sql: 'SELECT id FROM orders WHERE user_id = ?', baseline: { plan }, current: null },
      'GET /queries/2/suggestions': [{ id: 7, ruleCode: 'RESTORE_INDEX', type: 'INDEX', ddl: 'CREATE INDEX idx_user ON orders (user_id)', rewrittenSql: 'SELECT id FROM orders WHERE user_id = 1', guardStatus: 'PASSED', verification: null }],
    })
    const panel = within(await screen.findByRole('region', { name: '가장 느려진 쿼리: 느린 쿼리' }))
    expect(await panel.findByRole('button', { name: '수정 SQL 복사' })).toBeTruthy()
    expect(panel.getByRole('button', { name: '바꾼 쿼리 복사' })).toBeTruthy()
    expect(panel.getByText('orders').parentElement.textContent).toContain('접근 ALL, 인덱스 없음, 예상 200,000행')
    expect(panel.getByRole('link', { name: '검증과 다른 수정안 보기' }).getAttribute('href')).toBe('/queries/2')
  })
})
