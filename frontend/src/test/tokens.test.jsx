import { screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'
import { renderApp, session } from './renderApp.jsx'

const token = (overrides) => ({ id: 3, name: 'ci', createdBy: 'kim', createdAt: '2026-12-26T10:00:00', revokedAt: null, ...overrides })

describe('API 토큰', () => {
  it('발급한 토큰을 한 번 보여주고, 확인한 뒤 폐기한다', async () => {
    const calls = renderApp('/tokens', {
      'GET /tokens': [token()],
      'POST /tokens': [201, { id: 4, token: 'qs_secret' }],
      'DELETE /tokens/3': [204, null],
    })
    await userEvent.type(await screen.findByLabelText(/^이름/), 'deploy')
    await userEvent.click(screen.getByRole('button', { name: '토큰 발급' }))
    expect(await screen.findByText('qs_secret')).toBeTruthy()
    expect(calls).toContainEqual(['POST /tokens', { name: 'deploy' }])

    vi.spyOn(window, 'confirm').mockReturnValueOnce(false).mockReturnValueOnce(true)
    const revoke = screen.getByRole('button', { name: 'ci 폐기' })
    await userEvent.click(revoke)
    expect(calls.some(([key]) => key === 'DELETE /tokens/3')).toBe(false)
    await userEvent.click(revoke)
    expect(calls.some(([key]) => key === 'DELETE /tokens/3')).toBe(true)
    vi.restoreAllMocks()
  })

  it('작업 권한에는 메뉴도 화면도 없다', async () => {
    renderApp('/tokens', { 'GET /session': session('EDITOR') })
    expect(await screen.findByText(/없는 화면입니다/)).toBeTruthy()
    expect(screen.queryByRole('link', { name: 'API 토큰' })).toBeNull()
  })
})
