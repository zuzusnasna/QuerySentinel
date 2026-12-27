import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'
import { renderApp, session } from './renderApp.jsx'

const operator = session('OPERATOR', { teamName: '기본' })
const team = (id, name, overrides) => ({ id, name, createdAt: '2026-12-22T10:00:00', members: 1, isDefault: false, connection: null, alertSet: false, ...overrides })
const user = (id, username, overrides) => ({
  id, username, role: 'VIEWER', active: true, mustChangePassword: false, sso: false, pending: false,
  createdAt: '2026-12-22T10:00:00', lastLoginAt: null, teamId: 1, teamName: '기본', ...overrides,
})
const TEAMS = [team(1, '기본', { isDefault: true, serverDatabase: true }), team(2, '결제')]

describe('로컬 LLM 스위치', () => {
  it('운영 권한은 끄고 켤 수 있고, 켰는데 물을 수 없으면 이유를 보여준다', async () => {
    let enabled = false
    const calls = renderApp('/teams', {
      'GET /session': operator,
      'GET /teams': TEAMS,
      'GET /llm': () => ({ enabled, model: 'm', problem: enabled ? 'Ollama에 연결하지 못했습니다.' : null }),
      'PUT /llm': () => {
        enabled = true
        return { enabled, model: 'm', problem: null }
      },
    })
    const off = await screen.findByRole('switch', { name: '로컬 LLM 꺼짐' })
    expect(off.getAttribute('aria-checked')).toBe('false')
    await userEvent.click(off)
    expect((await screen.findByRole('switch', { name: '로컬 LLM 켜짐' })).getAttribute('aria-checked')).toBe('true')
    expect(await screen.findByText(/Ollama에 연결하지 못했습니다/)).toBeTruthy()
    expect(calls).toContainEqual(['PUT /llm', { enabled: true }])
  })
})

describe('팀', () => {
  it('팀을 만들고 DB를 연결하며, 접속하지 못한 이유를 보여주고 입력을 남긴다', async () => {
    let reachable = false
    const calls = renderApp('/teams', {
      'GET /session': operator,
      'GET /teams': () => [TEAMS[0], team(2, '결제', reachable && { connection: { host: 'db.pay', port: 3306, schema: 'pay', targetUsername: 'reader', sandboxUsername: 'sandbox' } })],
      'POST /teams': [201, team(3, '배송')],
      'PUT /teams/2/connection': () => (reachable ? [204] : [400, { detail: '대상 DB에 접속하지 못했습니다.' }]),
    })
    await userEvent.type(await screen.findByLabelText('새 팀 이름'), '배송')
    await userEvent.click(screen.getByRole('button', { name: '팀 만들기' }))
    expect(await screen.findByText('배송 팀을 만들었습니다.')).toBeTruthy()
    expect(calls).toContainEqual(['POST /teams', { name: '배송' }])

    expect(screen.queryByRole('button', { name: '기본 DB 연결' })).toBeNull()
    await userEvent.click(screen.getByRole('button', { name: '결제 DB 연결' }))
    await userEvent.type(screen.getByLabelText('호스트'), 'db.pay')
    await userEvent.type(screen.getByLabelText('스키마'), 'pay')
    await userEvent.type(screen.getByLabelText('대상 DB 아이디'), 'reader')
    await userEvent.type(screen.getByLabelText('대상 DB 비밀번호'), 'pw-1')
    await userEvent.type(screen.getByLabelText('샌드박스 DB 아이디'), 'sandbox')
    await userEvent.type(screen.getByLabelText('샌드박스 DB 비밀번호'), 'pw-2')
    await userEvent.click(screen.getByRole('button', { name: '접속해 보고 저장' }))
    expect((await screen.findByRole('alert')).textContent).toContain('대상 DB에 접속하지 못했습니다.')
    expect(screen.getByLabelText('호스트').value).toBe('db.pay')

    reachable = true
    await userEvent.click(screen.getByRole('button', { name: '접속해 보고 저장' }))
    expect(await screen.findByText('결제의 DB를 연결했습니다.')).toBeTruthy()
    expect(await screen.findByText('db.pay:3306/pay')).toBeTruthy()
    expect(calls).toContainEqual(['PUT /teams/2/connection', {
      engine: 'MYSQL', host: 'db.pay', port: 3306, schema: 'pay', targetUsername: 'reader', targetPassword: 'pw-1', sandboxUsername: 'sandbox', sandboxPassword: 'pw-2',
    }])
  })

  it('PostgreSQL을 고르면 데이터베이스 이름을 묻고 기본 포트를 바꾼다', async () => {
    const calls = renderApp('/teams', {
      'GET /session': operator,
      'GET /teams': [team(2, '결제', { connection: { engine: 'POSTGRES', database: 'shop', host: 'db.pay', port: 5432, schema: 'public', targetUsername: 'r', sandboxUsername: 's' } }), team(3, '배송')],
      'PUT /teams/3/connection': [204],
    })
    expect(await screen.findByText('PostgreSQL db.pay:5432/shop/public')).toBeTruthy()
    await userEvent.click(screen.getByRole('button', { name: '배송 DB 연결' }))
    expect(screen.queryByLabelText('데이터베이스')).toBeNull()
    await userEvent.selectOptions(screen.getByLabelText('DB 종류'), 'PostgreSQL')
    expect(screen.getByLabelText('포트').value).toBe('5432')
    for (const [label, value] of [['호스트', 'db.ship'], ['데이터베이스', 'ship'], ['스키마', 'public'], ['대상 DB 아이디', 'r'], ['대상 DB 비밀번호', 'p'], ['샌드박스 DB 아이디', 's'], ['샌드박스 DB 비밀번호', 'q']]) {
      await userEvent.type(screen.getByLabelText(label), value)
    }
    await userEvent.click(screen.getByRole('button', { name: '접속해 보고 저장' }))
    expect(await screen.findByText('배송의 DB를 연결했습니다.')).toBeTruthy()
    expect(calls).toContainEqual(['PUT /teams/3/connection', {
      engine: 'POSTGRES', database: 'ship', host: 'db.ship', port: 5432, schema: 'public', targetUsername: 'r', targetPassword: 'p', sandboxUsername: 's', sandboxPassword: 'q',
    }])
  })

  it('Oracle은 암호화 연결이 기본이고, 끄려면 직접 골라야 한다', async () => {
    const calls = renderApp('/teams', { 'GET /session': operator, 'GET /teams': [team(3, '배송')], 'PUT /teams/3/connection': [204] })
    await userEvent.click(await screen.findByRole('button', { name: '배송 DB 연결' }))
    await userEvent.selectOptions(screen.getByLabelText('DB 종류'), 'Oracle')
    expect(screen.getByLabelText('포트').value).toBe('2484')
    const relax = screen.getByRole('checkbox', { name: '암호화 없이 연결 (시험용)' })
    expect(relax.checked).toBe(false)
    await userEvent.click(relax)
    for (const [label, value] of [['호스트', 'db.ship'], ['서비스 이름', 'ship'], ['스키마', 'shop'], ['대상 DB 아이디', 'r'], ['대상 DB 비밀번호', 'p'], ['샌드박스 DB 아이디', 's'], ['샌드박스 DB 비밀번호', 'q']]) {
      await userEvent.type(screen.getByLabelText(label), value)
    }
    await userEvent.click(screen.getByRole('button', { name: '접속해 보고 저장' }))
    expect(await screen.findByText('배송의 DB를 연결했습니다.')).toBeTruthy()
    expect(calls).toContainEqual(['PUT /teams/3/connection', expect.objectContaining({ engine: 'ORACLE', port: 2484, insecureTransport: true })])
  })

  it('MySQL도 인증서 확인이 기본이고, 끄려면 직접 골라야 한다', async () => {
    const calls = renderApp('/teams', { 'GET /session': operator, 'GET /teams': [team(3, '배송')], 'PUT /teams/3/connection': [204] })
    await userEvent.click(await screen.findByRole('button', { name: '배송 DB 연결' }))
    const relax = screen.getByRole('checkbox', { name: '서버 인증서를 확인하지 않음 (시험용)' })
    expect(relax.checked).toBe(false)
    await userEvent.click(relax)
    for (const [label, value] of [['호스트', 'db.ship'], ['스키마', 'shop'], ['대상 DB 아이디', 'r'], ['대상 DB 비밀번호', 'p'], ['샌드박스 DB 아이디', 's'], ['샌드박스 DB 비밀번호', 'q']]) {
      await userEvent.type(screen.getByLabelText(label), value)
    }
    await userEvent.click(screen.getByRole('button', { name: '접속해 보고 저장' }))
    expect(await screen.findByText('배송의 DB를 연결했습니다.')).toBeTruthy()
    expect(calls).toContainEqual(['PUT /teams/3/connection', expect.objectContaining({ engine: 'MYSQL', insecureTransport: true })])
  })

  it('켜 둔 알림은 빈 주소를 보내 끈다', async () => {
    const calls = renderApp('/teams', { 'GET /session': operator, 'GET /teams': [team(2, '결제', { alertSet: true })], 'PUT /teams/2/alert': [204] })
    await userEvent.click(await screen.findByRole('button', { name: '결제 알림 설정' }))
    await userEvent.click(screen.getByRole('button', { name: '알림 끄기' }))
    expect(await screen.findByText('결제 팀의 알림을 껐습니다.')).toBeTruthy()
    expect(calls).toContainEqual(['PUT /teams/2/alert', { webhookUrl: '' }])
  })

  it('관리 권한에는 팀 화면이 없고, 운영 계정을 바꾸거나 운영 권한을 줄 수 없다', async () => {
    const calls = renderApp('/users', {
      'GET /session': session('ADMIN', { teamName: '결제' }),
      'GET /users?pending=true': [],
      'GET /users?pending=false': [user(2, 'boss', { role: 'OPERATOR' }), user(3, 'lee')],
    })
    expect((await screen.findByLabelText('boss 권한')).disabled).toBe(true)
    expect(screen.queryByRole('button', { name: 'boss 중지' })).toBeNull()
    expect(within(screen.getByLabelText('lee 권한')).queryByRole('option', { name: '운영' })).toBeNull()
    expect(screen.queryByRole('link', { name: '팀' })).toBeNull()
    expect(screen.queryByLabelText('lee 팀')).toBeNull()
    expect(screen.getByText('결제')).toBeTruthy()
    expect(calls.some(([key]) => key === 'GET /teams')).toBe(false)
  })

  it('운영 권한은 팀을 골라 승인하고, 확인을 받아 계정을 옮긴다', async () => {
    const calls = renderApp('/users', {
      'GET /session': operator,
      'GET /teams': TEAMS,
      'GET /users?pending=true': [user(4, 'park', { pending: true, active: false })],
      'GET /users?pending=false': [user(3, 'lee')],
      'PUT /users/3': user(3, 'lee'),
      'PUT /users/4': user(4, 'park'),
    })
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false)
    await waitFor(() => expect(screen.getByLabelText('lee 팀').disabled).toBe(false))
    await userEvent.selectOptions(screen.getByLabelText('lee 팀'), '결제')
    expect(calls.some(([key]) => key === 'PUT /users/3')).toBe(false)
    confirm.mockReturnValue(true)
    await userEvent.selectOptions(screen.getByLabelText('lee 팀'), '결제')
    await waitFor(() => expect(calls).toContainEqual(['PUT /users/3', { role: 'VIEWER', active: true, teamId: 2 }]))

    await waitFor(() => expect(screen.getByLabelText('park 팀').disabled).toBe(false))
    await userEvent.selectOptions(screen.getByLabelText('park 팀'), '결제')
    await userEvent.click(screen.getByRole('button', { name: 'park 승인' }))
    await waitFor(() => expect(calls).toContainEqual(['PUT /users/4', { role: 'VIEWER', active: true, teamId: 2 }]))
  })

  it('계정을 아이디와 팀으로 찾고 다음 쪽을 이어 부른다', async () => {
    renderApp('/users', {
      'GET /session': operator,
      'GET /teams': TEAMS,
      'GET /users?pending=true': [],
      'GET /users?pending=false': Array.from({ length: 50 }, (_, index) => user(index + 10, `u${index + 10}`)),
      'GET /users?pending=false&after=u59': [user(60, 'u60')],
      'GET /users?pending=false&search=le&teamId=2': [user(3, 'lee', { teamId: 2 })],
      'GET /users?pending=false&teamId=2': [],
    })
    await userEvent.click(await screen.findByRole('button', { name: '계정 더 보기' }))
    expect(await screen.findByLabelText('u60 권한')).toBeTruthy()
    expect(screen.queryByRole('button', { name: '계정 더 보기' })).toBeNull()

    await userEvent.selectOptions(screen.getByLabelText('팀으로 거르기'), '결제')
    expect(await screen.findByText('조건에 맞는 계정이 없습니다.')).toBeTruthy()
    await userEvent.type(screen.getByLabelText('아이디로 찾기'), 'le')
    await userEvent.click(screen.getByRole('button', { name: '찾기' }))
    expect(await screen.findByLabelText('lee 권한')).toBeTruthy()
  })

  it('서버 설정에 DB가 없으면 기본 팀도 화면에서 연결하고, 알림은 서버 설정을 쓴다', async () => {
    renderApp('/teams', { 'GET /session': operator, 'GET /teams': [team(1, '기본', { isDefault: true, serverDatabase: false })] })
    expect(await screen.findByRole('button', { name: '기본 DB 연결' })).toBeTruthy()
    expect(screen.getByText('연결 전')).toBeTruthy()
    expect(screen.getByText('서버 설정 사용')).toBeTruthy()
    expect(screen.queryByRole('button', { name: '기본 알림 설정' })).toBeNull()
  })

  it.each([
    ['VIEWER', '운영 담당자에게 DB 연결을 요청하세요'],
    ['OPERATOR', '팀 화면에서 연결하세요'],
  ])('팀 DB가 없으면 %s에게 장애가 아니라 할 일을 알린다', async (role, message) => {
    renderApp('/account', {
      'GET /session': session(role, { teamName: '결제' }),
      'GET /health/dependencies': { tool: 'UP', target: 'NOT_SET', sandbox: 'NOT_SET' },
    })
    expect(await screen.findByText('팀 DB 연결 전')).toBeTruthy()
    expect(screen.getAllByRole('status').some((each) => each.textContent.includes(message))).toBe(true)
    expect(screen.queryByText(/연결 안 됨/)).toBeNull()
  })
})
