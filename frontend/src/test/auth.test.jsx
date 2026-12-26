import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'
import { renderApp, session } from './renderApp.jsx'

describe('로그인', () => {
  it('로그인해야 데이터를 부르고, 세션이 끝나면 다시 로그인 화면으로 간다', async () => {
    let expired = false
    let loggedIn = false
    document.cookie = 'XSRF-TOKEN=token'
    const calls = renderApp('/queries', {
      'GET /session': () => (loggedIn ? session('EDITOR') : { authenticated: false }),
      'POST /login': () => { loggedIn = true; return [204, null] },
      'GET /queries': () => (expired ? [401, null] : [{ id: 1, name: '주문', sql: 'SELECT 1', createdAt: 'x' }]),
      'DELETE /queries/1': [401, null],
    })
    await userEvent.type(await screen.findByLabelText('아이디'), 'kim')
    await userEvent.type(screen.getByLabelText('비밀번호'), 'long-password')
    expect(calls.some(([key]) => key === 'GET /queries')).toBe(false)
    await userEvent.click(screen.getByRole('button', { name: '로그인' }))
    expect(await screen.findByRole('link', { name: '주문' })).toBeTruthy()
    expect(calls).toContainEqual(['POST /login', { username: 'kim', password: 'long-password' }])

    expired = true
    vi.stubGlobal('confirm', () => true)
    await userEvent.click(screen.getByRole('button', { name: '주문 삭제' }))
    expect(await screen.findByLabelText('비밀번호')).toBeTruthy()
    expect(screen.queryByRole('link', { name: '주문' })).toBeNull()
  })

  it('쓰는 중에 세션 확인이 실패해도 화면과 입력을 남기고 다시 시도하게 한다', async () => {
    const user = (id, username) => ({ id, username, role: 'EDITOR', active: true, mustChangePassword: false, sso: false, pending: false, createdAt: 'x', lastLoginAt: null })
    let busy = false
    renderApp('/users', {
      'GET /session': () => (busy ? [429, { detail: '요청이 많습니다.' }] : session('ADMIN')),
      'GET /users?pending=true': [],
      'GET /users?pending=false': [user(1, 'kim'), user(2, 'lee')],
      'PUT /users/2': () => { busy = true; return user(2, 'lee') },
    })
    await userEvent.type(await screen.findByLabelText('아이디'), 'park')
    await userEvent.selectOptions(await screen.findByLabelText('lee 권한'), 'VIEWER')
    expect((await screen.findByRole('alert')).textContent).toContain('요청이 많습니다.')
    expect(screen.getByLabelText('아이디').value).toBe('park')

    busy = false
    await userEvent.click(screen.getByRole('button', { name: '다시 시도' }))
    await waitFor(() => expect(screen.queryByRole('alert')).toBeNull())
    expect(screen.getByLabelText('아이디').value).toBe('park')
  })

  it('처음부터 세션을 확인하지 못하면 오류와 다시 시도를 보여준다', async () => {
    renderApp('/', { 'GET /session': [503, { detail: '잠시 뒤 다시 시도하세요.' }] })
    expect((await screen.findByRole('alert')).textContent).toContain('잠시 뒤 다시 시도하세요.')
    expect(screen.getByRole('button', { name: '다시 시도' })).toBeTruthy()
  })

  it('비밀번호가 틀리면 이유를 보여준다', async () => {
    renderApp('/', { 'GET /session': { authenticated: false }, 'POST /login': [401, { detail: '비밀번호가 맞지 않습니다.' }] })
    await userEvent.type(await screen.findByLabelText('아이디'), 'kim')
    await userEvent.type(screen.getByLabelText('비밀번호'), 'wrong')
    await userEvent.click(screen.getByRole('button', { name: '로그인' }))
    expect((await screen.findByRole('alert')).textContent).toContain('비밀번호가 맞지 않습니다.')
  })
})

describe('계정과 권한', () => {
  it('보기 권한에는 바꾸는 버튼과 관리 메뉴가 없다', async () => {
    renderApp('/queries', {
      'GET /session': session('VIEWER'),
      'GET /queries': [{ id: 1, name: '주문', sql: 'SELECT 1', createdAt: 'x' }],
    })
    expect(await screen.findByRole('link', { name: '주문' })).toBeTruthy()
    expect(screen.queryByRole('button', { name: '주문 삭제' })).toBeNull()
    expect(screen.queryByRole('button', { name: '등록하고 기준 측정' })).toBeNull()
    expect(screen.queryByRole('link', { name: '작업 기록' })).toBeNull()
  })

  it('임시 비밀번호를 바꾸기 전에는 다른 화면을 열지 않는다', async () => {
    const calls = renderApp('/', {
      'GET /session': session('EDITOR', { mustChangePassword: true }),
      'POST /account/password': [204, null],
    })
    expect(await screen.findByRole('heading', { name: '비밀번호를 먼저 바꾸세요' })).toBeTruthy()
    expect(screen.queryByRole('navigation')).toBeNull()
    await userEvent.type(screen.getByLabelText('지금 비밀번호'), 'temporary-pw-1')
    await userEvent.type(screen.getByLabelText('새 비밀번호 (12자 이상)'), 'my-own-password')
    await userEvent.type(screen.getByLabelText('새 비밀번호 확인'), 'different')
    await userEvent.click(screen.getByRole('button', { name: '비밀번호 바꾸기' }))
    expect((await screen.findByRole('alert')).textContent).toContain('서로 다릅니다')

    await userEvent.clear(screen.getByLabelText('새 비밀번호 확인'))
    await userEvent.type(screen.getByLabelText('새 비밀번호 확인'), 'my-own-password')
    await userEvent.click(screen.getByRole('button', { name: '비밀번호 바꾸기' }))
    expect(await screen.findByText(/새 비밀번호로 다시 로그인하세요/)).toBeTruthy()
    expect(calls).toContainEqual(['POST /account/password', { current: 'temporary-pw-1', next: 'my-own-password' }])
  })

  it('계정을 만들고 권한을 바꾸되, 내 계정은 바꾸지 못한다', async () => {
    const user = (id, username, role) => ({ id, username, role, active: true, mustChangePassword: false, createdAt: 'x', lastLoginAt: null })
    const calls = renderApp('/users', {
      'GET /users?pending=true': [user(2, 'lee', 'EDITOR')],
      'GET /users?pending=false': [user(1, 'kim', 'ADMIN'), user(2, 'lee', 'EDITOR')],
      'POST /users': [201, user(3, 'park', 'EDITOR')],
      'PUT /users/2': user(2, 'lee', 'VIEWER'),
    })
    await userEvent.type(await screen.findByLabelText('아이디'), 'park')
    await userEvent.type(screen.getByLabelText('임시 비밀번호 (12자 이상)'), 'temporary-pw-1')
    await userEvent.click(screen.getByRole('button', { name: '계정 만들기' }))
    expect(await screen.findByText(/park 계정을 만들었습니다/)).toBeTruthy()
    expect(calls).toContainEqual(['POST /users', { username: 'park', password: 'temporary-pw-1', role: 'EDITOR' }])

    expect(screen.getByLabelText('kim 권한').disabled).toBe(true)
    await userEvent.selectOptions(screen.getByLabelText('lee 권한'), 'VIEWER')
    await waitFor(() => expect(calls).toContainEqual(['PUT /users/2', { role: 'VIEWER', active: true }]))
  })

  it('SSO가 켜져 있으면 로그인 링크를 보이고, 로그아웃한 뒤에도 남긴다', async () => {
    let signedIn = false
    renderApp('/account', {
      'GET /session': () => (signedIn ? session('EDITOR', { sso: true, ssoName: null }) : { authenticated: false, ssoName: '회사 계정' }),
      'POST /login': () => { signedIn = true; return [204] },
      'POST /logout': () => { signedIn = false; return [204] },
    })
    expect((await screen.findByRole('link', { name: '회사 계정으로 로그인' })).getAttribute('href')).toBe('/api/sso')
    await userEvent.type(screen.getByLabelText('아이디'), 'kim')
    await userEvent.type(screen.getByLabelText('비밀번호'), 'pw')
    await userEvent.click(screen.getByRole('button', { name: '로그인' }))
    expect(await screen.findByText(/비밀번호는 회사 계정에서 바꾸세요/)).toBeTruthy()
    expect(screen.queryByRole('button', { name: '비밀번호 바꾸기' })).toBeNull()
    await userEvent.click(screen.getByRole('button', { name: '로그아웃' }))
    expect(await screen.findByRole('link', { name: '회사 계정으로 로그인' })).toBeTruthy()
  })

  it('SSO가 꺼져 있으면 비밀번호 로그인만 보인다', async () => {
    renderApp('/', { 'GET /session': { authenticated: false, ssoName: null } })
    expect(await screen.findByRole('button', { name: '로그인' })).toBeTruthy()
    expect(screen.queryByRole('link')).toBeNull()
  })

  it.each([
    ['pending', '관리자가 승인하면'],
    ['disabled', '중지된 계정'],
    ['unavailable', '연결할 수 없습니다'],
    ['failed', 'SSO 로그인에 실패했습니다'],
    ['constructor', 'SSO 로그인에 실패했습니다'],
    ['call-010-1234', 'SSO 로그인에 실패했습니다'],
  ])('SSO 실패 이유 %s를 정해 둔 문구로 알린다', async (reason, message) => {
    renderApp(`/?sso=${reason}`, { 'GET /session': { authenticated: false, ssoName: '회사 계정' } })
    expect((await screen.findByRole('alert')).textContent).toContain(message)
    expect(document.body.textContent).not.toContain(reason)
  })

  it('승인 대기 계정은 고른 권한으로 승인하고, SSO 계정에는 비밀번호 재설정이 없다', async () => {
    const user = (id, username, overrides) => ({ id, username, role: 'VIEWER', active: true, mustChangePassword: false, sso: false, pending: false, createdAt: '2026-12-22T10:00:00', lastLoginAt: null, ...overrides })
    let approved = false
    const calls = renderApp('/users', {
      'GET /users?pending=false': () => [user(1, 'kim'), user(2, 'lee'), user(3, 'choi', { sso: true }), user(4, 'park', { sso: true, active: approved, pending: !approved })],
      'GET /users?pending=true': () => (approved ? [] : [user(4, 'park', { sso: true, active: false, pending: true })]),
      'PUT /users/4': () => { approved = true; return user(4, 'park', { sso: true, role: 'EDITOR' }) },
    })
    const waiting = await screen.findByRole('region', { name: '승인 대기 1명' })
    await userEvent.selectOptions(within(waiting).getByLabelText('park 권한'), 'EDITOR')
    expect(calls.some(([key]) => key === 'PUT /users/4')).toBe(false)
    expect(screen.getByRole('button', { name: 'lee 비밀번호 재설정' })).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'choi 비밀번호 재설정' })).toBeNull()

    await userEvent.click(within(waiting).getByRole('button', { name: 'park 승인' }))
    expect(await screen.findByText('park 계정을 승인했습니다.')).toBeTruthy()
    expect(calls).toContainEqual(['PUT /users/4', { role: 'EDITOR', active: true }])
    expect(await screen.findByRole('button', { name: 'park 중지' })).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'park 승인' })).toBeNull()
  })

  it('SSO 로그인을 작업 기록에 표시한다', async () => {
    const entry = { id: 1, at: '2026-12-22T10:00:00', username: 'lee', action: 'GET /api/sso/callback', detail: 'pending', status: 401, ip: '10.0.0.1' }
    renderApp('/audit', { 'GET /audit?username=': [entry] })
    const row = await screen.findByRole('row', { name: /SSO 로그인/ })
    expect(within(row).getByText('실패')).toBeTruthy()
    expect(within(row).getByText('승인 대기')).toBeTruthy()
  })

  it('작업 기록을 읽을 수 있는 말로 보여주고 이전 기록을 이어 부른다', async () => {
    const entry = (id) => ({ id, at: '2026-12-22T10:00:00', username: 'lee', action: 'DELETE /api/queries/{id}', detail: `주문 ${id}`, status: id === 60 ? 403 : 204, ip: '10.0.0.1' })
    renderApp('/audit', {
      'GET /audit?username=': Array.from({ length: 50 }, (_, index) => entry(60 - index)),
      'GET /audit?before=11&username=': [entry(10)],
    })
    const rows = await screen.findAllByRole('row')
    expect(within(rows[1]).getByText('쿼리 삭제')).toBeTruthy()
    expect(within(rows[1]).getByText('권한 없음')).toBeTruthy()
    await userEvent.click(screen.getByRole('button', { name: '이전 기록 더 보기' }))
    expect(await screen.findByText('주문 10')).toBeTruthy()
    expect(screen.queryByRole('button', { name: '이전 기록 더 보기' })).toBeNull()
  })
})
