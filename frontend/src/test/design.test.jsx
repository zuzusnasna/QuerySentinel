import { screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it } from 'vitest'
import { findMarks } from '../marks.js'
import { buildTimeline } from '../timeline.js'
import { renderApp } from './renderApp.jsx'

describe('화면 모드', () => {
  afterEach(() => {
    delete document.documentElement.dataset.theme
    localStorage.clear()
  })

  it('고른 모드를 적용하고 기억하며, 자동이면 기기 설정에 맡긴다', async () => {
    renderApp('/account', {})
    await userEvent.click(await screen.findByRole('button', { name: '다크' }))
    expect(document.documentElement.dataset.theme).toBe('dark')
    expect(localStorage.getItem('theme')).toBe('dark')
    expect(screen.getByRole('button', { name: '다크' }).getAttribute('aria-pressed')).toBe('true')
    await userEvent.click(screen.getByRole('button', { name: '자동' }))
    expect(document.documentElement.dataset.theme).toBeUndefined()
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
