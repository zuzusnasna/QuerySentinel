import { screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it } from 'vitest'
import { findMarks } from '../marks.js'
import { buildScale, niceTicks, timeTicks } from '../scale.js'
import { buildTimeline } from '../timeline.js'
import { renderApp } from './renderApp.jsx'

describe('화면 모드', () => {
  afterEach(() => {
    delete document.documentElement.dataset.theme
    delete document.documentElement.dataset.palette
    localStorage.clear()
  })

  it('고른 모드를 적용하고 기억하며, 고르기 전에는 기기 설정의 모드를 눌러 보인다', async () => {
    renderApp('/account', {})
    expect((await screen.findByRole('button', { name: '라이트' })).getAttribute('aria-pressed')).toBe('true')
    await userEvent.click(screen.getByRole('button', { name: '다크' }))
    expect(document.documentElement.dataset.theme).toBe('dark')
    expect(localStorage.getItem('theme')).toBe('dark')
    expect(screen.getByRole('button', { name: '다크' }).getAttribute('aria-pressed')).toBe('true')
    await userEvent.click(screen.getByRole('button', { name: '초록' }))
    expect(document.documentElement.dataset.palette).toBe('green')
    expect(screen.queryByRole('button', { name: '자동' })).toBeNull()
  })
})

describe('쿼리에서 문제가 있는 부분', () => {
  const marked = (sql, finding) => findMarks(sql, { reason: '', ddl: null, ...finding }).map(([start, end]) => sql.slice(start, end))

  it('인덱스가 필요한 컬럼은 조건과 정렬에 쓴 자리만 표시한다', () => {
    expect(marked('SELECT user_id FROM orders o WHERE o.user_id = ? ORDER BY `created_at`', { ddl: 'CREATE INDEX `idx` ON `orders` (`user_id`, `created_at`)' }))
      .toEqual(['o.user_id', '`created_at`'])
  })

  it('이유에 적힌 식은 띄어쓰기와 백틱이 달라도 찾는다', () => {
    expect(marked('SELECT id FROM orders WHERE date( `created_at` )=?', { reason: '`DATE(created_at) = ?`는 행마다 계산합니다.' }))
      .toEqual(['date( `created_at` )=?'])
  })

  it('찾지 못하면 아무것도 표시하지 않는다', () => {
    expect(marked('SELECT id FROM orders', { ddl: 'CREATE INDEX `idx` ON `orders` (`user_id`)' })).toEqual([])
  })
})

describe('전체 상태의 변화', () => {
  const point = (minute, status) => ({ status, checkedAt: `2026-12-22T10:${minute}:30` })

  it('점검하지 않은 쿼리는 직전 판정으로 센다', () => {
    const timeline = buildTimeline([
      { history: [point('00', 'OK'), point('10', 'FAIL')] },
      { history: [point('00', 'OK')] },
      { history: [] },
    ])
    expect(timeline.map(({ OK, FAIL }) => [OK, FAIL])).toEqual([[2, 0], [1, 1]])
  })
})

describe('그래프 눈금', () => {
  it('1, 2, 5 단위로 끊고 가장 큰 값을 덮는다', () => {
    expect(niceTicks(11, true)).toEqual([0, 5, 10, 15])
    expect(niceTicks(0.7)).toEqual([0, 0.2, 0.4, 0.6, 0.8])
    expect(niceTicks(1, true)).toEqual([0, 1])
  })

  it('값이 크게 벌어지면 10배 간격으로 바꾼다', () => {
    const scale = buildScale([0.21, 177])
    expect(scale.log).toBe(true)
    expect(scale.ticks).toEqual([0.1, 1, 10, 100, 1000])
    expect(scale.at(10)).toBeCloseTo(0.5)
    expect(scale.at(0)).toBe(0)
    expect(buildScale([20, 40]).log).toBe(false)
  })

  it('날짜가 바뀌는 자리에 날짜를, 같은 날이면 시각을 적는다', () => {
    expect(timeTicks(['2026-12-21T09:00:00', '2026-12-21T17:00:00', '2026-12-22T01:00:00'], 1))
      .toEqual([{ index: 0, label: '12. 21.' }, { index: 2, label: '12. 22.' }])
    expect(timeTicks(['2026-12-21T09:05:00', '2026-12-21T17:00:00'], 1).map(({ label }) => label)).toEqual(['09:05', '17:00'])
  })
})
