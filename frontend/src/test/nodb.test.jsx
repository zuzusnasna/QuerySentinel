import { screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { renderApp } from './renderApp.jsx'

const NOT_SET = { 'GET /health/dependencies': { tool: 'UP', target: 'NOT_SET', sandbox: 'NOT_SET' } }

describe('팀에 DB가 없을 때', () => {
  it('대시보드는 지난 결과를 지금 상태처럼 말하지 않고 전체 점검을 막는다', async () => {
    renderApp('/', {
      ...NOT_SET,
      'GET /dashboard/summary': {
        ok: 1, warn: 0, fail: 0, unchecked: 0,
        queries: [{ id: 1, name: '지난 쿼리', state: 'OK', reasons: [], checkedAt: '2026-12-20T00:00:00', baselineMs: 1, history: [] }],
      },
      'GET /diagnoses': [],
    })
    expect(await screen.findByRole('heading', { name: 'DB가 연결되지 않아 점검할 수 없습니다' })).toBeTruthy()
    expect(screen.queryByText(/느려진 쿼리가 없습니다/)).toBeNull()
    expect(screen.getByRole('button', { name: '전체 다시 점검' }).disabled).toBe(true)
  })

  it('인덱스 점검은 오류와 다시 시도 대신 점검할 수 없다고만 알린다', async () => {
    renderApp('/indexes', NOT_SET)
    expect(await screen.findByRole('heading', { name: '연결된 DB가 없어 인덱스를 점검할 수 없습니다.' })).toBeTruthy()
    expect(screen.queryByRole('button', { name: '다시 시도' })).toBeNull()
  })
})
