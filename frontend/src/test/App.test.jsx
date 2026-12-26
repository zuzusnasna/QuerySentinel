import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { lazy } from 'react'
import { describe, expect, it, vi } from 'vitest'
import { buildReport } from '../report.js'
import { breakLines } from '../sql.js'
import { pollWhile } from '../api/polling.js'
import PageBoundary from '../components/PageBoundary.jsx'
import { renderApp, session } from './renderApp.jsx'

const scan = { table: 'orders', accessType: 'ALL', key: null, rows: 200000, extra: 'Using where' }
const ref = { table: 'orders', accessType: 'ref', key: 'idx_user', rows: 10, extra: null }

const measurement = (plan, execTimeMs, rowsExamined) => ({
  id: 1, execTimeMs, rowsExamined, rowsReturned: 10, plan: [plan], analyzeTree: null, sampleCount: 5, measuredAt: '2026-12-22T10:00:00',
})

const suggestion = (overrides) => ({
  id: 7, ruleCode: 'RESTORE_INDEX', type: 'INDEX', ddl: 'CREATE INDEX `idx_user` ON `orders` (`user_id`)', rewrittenSql: null,
  cacheGuide: null, rationale: '인덱스가 사라졌습니다.', expectedImprovement: '기준 수준', evidence: [scan],
  guardStatus: 'PASSED', guardReason: null, verification: null, ...overrides,
})

describe('쿼리 상태', () => {
  it('실패한 쿼리를 맨 위에 이유와 함께 보여준다', async () => {
    renderApp('/', {
      'GET /dashboard/summary': {
        ok: 1, warn: 0, fail: 1, unchecked: 0,
        queries: [
          { id: 1, name: '정상 쿼리', state: 'OK', timeRatio: 1, rowsRatio: 1, reasons: [], checkedAt: null, baselineMs: 1, history: [] },
          { id: 2, name: '느린 쿼리', state: 'FAIL', timeRatio: 250, rowsRatio: 20000, reasons: ['전체 스캔으로 바뀜'], checkedAt: '2026-12-22T10:01:00', baselineMs: 0.2, history: [{ status: 'FAIL', execTimeMs: 50, rowsExamined: 200000, checkedAt: 'x' }] },
        ],
      },
    })
    const rows = (await screen.findAllByRole('row')).slice(1)
    expect(within(rows[0]).getByText('실패')).toBeTruthy()
    expect(within(rows[0]).getByText('전체 스캔으로 바뀜')).toBeTruthy()
    expect(within(rows[0]).getByText('20,000배')).toBeTruthy()
    expect(await screen.findByText('샌드박스 DB 연결 안 됨')).toBeTruthy()
    expect(within(rows[0]).getByText('50.0 ms')).toBeTruthy()
    expect(screen.getByText('요약').nextSibling.textContent).toContain('느린 쿼리에 조치가 필요합니다. 전체 스캔으로 바뀜 나머지 1개는 정상입니다.')

    // 맨 위 그래프에도 같은 쿼리의 링크가 있으므로 표 안에서만 본다
    const listed = (name) => within(screen.getByRole('table')).queryByRole('link', { name })
    await userEvent.click(screen.getByRole('button', { name: '정상 1' }))
    expect(listed('느린 쿼리')).toBeNull()
    await userEvent.click(screen.getByRole('button', { name: '전체 2' }))
    await userEvent.type(screen.getByRole('searchbox'), '느린')
    expect(listed('정상 쿼리')).toBeNull()
    expect(listed('느린 쿼리')).toBeTruthy()
  })

  it('쿼리가 없으면 등록을 안내한다', async () => {
    renderApp('/', { 'GET /dashboard/summary': { ok: 0, warn: 0, fail: 0, unchecked: 0, queries: [] } })
    expect(await screen.findByText(/감시할 쿼리를 등록하세요/)).toBeTruthy()
    expect(screen.getByRole('link', { name: '쿼리 등록하기' }).getAttribute('href')).toBe('/queries')
  })

  it('서버 오류의 설명을 보여준다', async () => {
    renderApp('/', { 'GET /dashboard/summary': [503, { detail: 'target DB에 연결할 수 없습니다.' }] })
    expect((await screen.findByRole('alert')).textContent).toContain('target DB에 연결할 수 없습니다.')
  })
})

describe('쿼리 상세', () => {
  const detail = {
    'GET /queries/2': { id: 2, name: '느린 쿼리', executableSql: 'SELECT id FROM orders WHERE user_id = 1' },
    'GET /queries/2/comparison': {
      sql: 'SELECT id FROM orders WHERE user_id = 1',
      baseline: measurement(ref, 0.2, 10),
      current: measurement(scan, 50, 200000),
      check: { status: 'FAIL', reasons: ['조회 행 수가 늘었습니다.'], timeRatio: 250, rowsRatio: 20000, checkedAt: '2026-12-22T10:01:00' },
      missingIndexes: [{ name: 'idx_user', columns: ['user_id'] }],
    },
    'GET /queries/2/history': [
      { status: 'OK', execTimeMs: 0.2, rowsExamined: 10, checkedAt: '2026-12-22T09:00:00' },
      { status: 'FAIL', execTimeMs: null, rowsExamined: null, checkedAt: '2026-12-22T09:30:00' },
      { status: 'FAIL', execTimeMs: 50, rowsExamined: 200000, checkedAt: '2026-12-22T10:01:00' },
    ],
  }

  it('전후 계획에서 달라진 칸과 사라진 인덱스를 표시한다', async () => {
    renderApp('/queries/2', { ...detail, 'GET /queries/2/suggestions': [] })
    const current = await screen.findByRole('table', { name: '현재 실행 계획' })
    expect(within(current).getByText('ALL').className).toBe('changed')
    expect(within(current).getByText('없음').className).toBe('changed')
    expect(screen.getByText('idx_user (user_id)')).toBeTruthy()
  })

  it('검증을 누르면 끝날 때까지 조회해 실측 결과를 보여준다', async () => {
    let polls = 0
    const calls = renderApp('/queries/2', {
      ...detail,
      'POST /suggestions/7/verify': [202, { id: 9, status: 'PENDING' }],
      'GET /queries/2/suggestions': () => {
        polls += 1
        if (polls === 1) return [suggestion()]
        if (polls === 2) return [suggestion({ verification: { id: 9, status: 'RUNNING' } })]
        return [suggestion({
          verification: {
            id: 9, status: 'VERIFIED', before: measurement(scan, 50, 200000), after: measurement(ref, 0.2, 10),
            timeImprovementPct: 99.6, rowsImprovementPct: 99.995, resultEquivalent: null, message: null, indexSizeBytes: 5 * 1024 * 1024, writeBeforeMs: 10, writeAfterMs: 14,
            report: { findings: ['예상은 약 10행, 실측은 10행입니다.'], cautions: ['운영 테이블이 크면 주의하세요.'], rollbackDdl: 'ALTER TABLE `orders` DROP INDEX `idx_user`' },
            impacts: [{ queryId: 5, name: '이웃 쿼리', status: 'WARN', beforeMs: 10, afterMs: 20, beforeRows: 100, afterRows: 100 }],
          },
        })]
      },
    })
    await userEvent.click(await screen.findByRole('button', { name: '샌드박스에서 검증' }))
    expect((await screen.findByRole('button', { name: '샌드박스에서 검증 중' })).disabled).toBe(true)
    const result = await screen.findByRole('region', { name: '샌드박스 검증 결과' }, { timeout: 3000 })
    expect(within(result).getByText('99.6% 감소')).toBeTruthy()
    expect(within(result).getByText('99.9% 감소')).toBeTruthy()
    expect(within(result).getByText('5.0 MB 늘어남')).toBeTruthy()
    expect(within(result).getByText('10.0 ms → 14.0 ms')).toBeTruthy()
    expect(within(result).getByText(/예상은 약 10행/)).toBeTruthy()
    expect(within(result).getByRole('button', { name: '되돌릴 때 쓸 DDL 복사' })).toBeTruthy()
    const impact = within(result).getByRole('row', { name: /이웃 쿼리/ })
    expect(within(impact).getByText('경고')).toBeTruthy()
    expect(calls.filter(([key]) => key === 'POST /suggestions/7/verify')).toHaveLength(1)
  })

  it('캐싱과 차단된 수정안에는 검증 버튼이 없다', async () => {
    renderApp('/queries/2', {
      ...detail,
      'GET /queries/2/suggestions': [
        suggestion({ type: 'CACHE', ddl: null, cacheGuide: 'SET key EX 60' }),
        suggestion({ id: 8, guardStatus: 'REJECTED', guardReason: '인덱스 추가만 허용' }),
      ],
    })
    expect(await screen.findByText('Redis 캐싱')).toBeTruthy()
    expect(screen.getByText(/안전장치가 차단했습니다: 인덱스 추가만 허용/)).toBeTruthy()
    expect(screen.queryByRole('button', { name: '샌드박스에서 검증' })).toBeNull()
  })

  it('로컬 LLM의 답이 오면 수정안을 보여주고, 실측 전에는 권하지 않는다', async () => {
    let answered = false
    const fromLlm = suggestion({ ruleCode: 'LLM', type: 'REWRITE', ddl: null, rewrittenSql: 'SELECT 1 FROM orders', rationale: 'LLM의 설명' })
    renderApp('/queries/2', {
      ...detail,
      'GET /queries/2/suggestions': () => (answered ? [fromLlm] : []),
      'GET /queries/2/llm': () => {
        if (answered) return { status: 'DONE', message: null }
        answered = true
        return { status: 'RUNNING', message: null }
      },
    })
    expect(await screen.findByText(/로컬 LLM에 묻고 있습니다/)).toBeTruthy()
    expect(await screen.findByText('LLM의 설명', {}, { timeout: 3000 })).toBeTruthy()
    expect(screen.getAllByText('LLM의 설명')).toHaveLength(1)
    expect(screen.getByText(/개선을 확인하지 못했으니 적용하지 마세요/)).toBeTruthy()
    expect(screen.queryByRole('button', { name: '적용 후 효과 측정' })).toBeNull()
  })

  it('로컬 LLM이 답하지 못한 이유를 보여준다', async () => {
    renderApp('/queries/2', {
      ...detail, 'GET /queries/2/suggestions': [],
      'GET /queries/2/llm': { status: 'FAILED', message: 'Ollama에 연결하지 못했습니다.' },
    })
    expect(await screen.findByText(/수정안을 받지 못했습니다: Ollama에 연결하지 못했습니다/)).toBeTruthy()
  })

  it('추이에서 실행하지 못한 점검은 선에서 빼고 표에 남긴다', async () => {
    renderApp('/queries/2', { ...detail, 'GET /queries/2/suggestions': [] })
    expect(await screen.findByRole('img', { name: '최근 2회 점검의 실행 시간' })).toBeTruthy()
    await userEvent.click(screen.getByText('점검 기록 표로 보기'))
    expect(within(screen.getByText('점검 기록 표로 보기').closest('details')).getAllByRole('row')).toHaveLength(4)
  })

  it('기준을 다시 잴 때는 확인을 받는다', async () => {
    vi.stubGlobal('confirm', () => false)
    const calls = renderApp('/queries/2', { ...detail, 'GET /queries/2/suggestions': [] })
    await userEvent.click(await screen.findByRole('button', { name: '기준 다시 측정' }))
    expect(calls.some(([key]) => key.startsWith('POST'))).toBe(false)
  })
})

describe('쿼리 관리', () => {
  async function fill(params) {
    await userEvent.type(await screen.findByLabelText('이름'), '새 쿼리')
    await userEvent.type(screen.getByLabelText(/^SQL/), 'SELECT id FROM orders WHERE id = ?')
    if (params) await userEvent.type(screen.getByLabelText(/^파라미터/), params)
    await userEvent.click(screen.getByRole('button', { name: '등록하고 기준 측정' }))
  }

  it('등록한 뒤 바로 기준을 측정한다', async () => {
    const calls = renderApp('/queries', {
      'GET /queries': [],
      'POST /queries': [201, { id: 3, name: '새 쿼리' }],
      'POST /queries/3/baseline': measurement(ref, 1, 1),
    })
    await fill('[[5]')
    expect(await screen.findByText('새 쿼리 보기')).toBeTruthy()
    const posts = calls.filter(([key]) => key.startsWith('POST'))
    expect(posts).toEqual([
      ['POST /queries', { name: '새 쿼리', sql: 'SELECT id FROM orders WHERE id = ?', params: [5], moreParams: [] }],
      ['POST /queries/3/baseline', undefined],
    ])
  })

  it('줄마다 파라미터 세트 하나로 보낸다', async () => {
    const calls = renderApp('/queries', { 'GET /queries': [], 'POST /queries': [201, { id: 3, name: '새 쿼리' }], 'POST /queries/3/baseline': measurement(ref, 1, 1) })
    await fill('[[5]{enter}[[6]{enter}')
    expect(await screen.findByText('새 쿼리 보기')).toBeTruthy()
    expect(calls.find(([key]) => key === 'POST /queries')[1]).toMatchObject({ params: [5], moreParams: [[6]] })
  })

  it('파라미터가 JSON 배열이 아니면 보내지 않고 입력을 남긴다', async () => {
    const calls = renderApp('/queries', { 'GET /queries': [] })
    await fill('5')
    await waitFor(() => expect(screen.getByRole('alert').textContent).toContain('JSON 배열'))
    expect(calls.some(([key]) => key.startsWith('POST'))).toBe(false)
    expect(screen.getByLabelText('이름').value).toBe('새 쿼리')
  })
})

describe('인덱스 점검', () => {
  it('중복 인덱스와 정리할 DDL을 보여준다', async () => {
    renderApp('/indexes', {
      'GET /schema/indexes': [{
        table: 'items', estimatedRows: 1000,
        indexes: [
          { name: 'idx_a', unique: false, columns: ['a'], usedBy: ['주문 항목'], coveredBy: 'idx_ab', cleanup: { hideDdl: 'HIDE a', showDdl: 'SHOW a', dropDdl: 'DROP a' } },
          { name: 'idx_ab', unique: false, columns: ['a', 'b'], usedBy: [], coveredBy: null, cleanup: null },
        ],
        hidden: [{ name: 'idx_old', cleanup: { hideDdl: 'x', showDdl: 'SHOW old', dropDdl: 'DROP old' } }],
      }],
      'GET /schema/index-usage': {
        unavailable: null, since: '2026-01-01T00:00:00Z', recent: true, caution: '복제본의 통계도 확인하세요.',
        unused: [{ table: 'items', name: 'idx_z', columns: ['z'], usedBy: [], cleanup: { hideDdl: null, showDdl: null, dropDdl: 'DROP z' } }],
        merges: [{ table: 'items', indexes: [{ name: 'idx_cd', columns: ['c', 'd'], reads: 3 }, { name: 'idx_ce', columns: ['c', 'e'], reads: 1 }], columns: ['c', 'd', 'e'], createDdl: 'CREATE cde', dropDdls: ['DROP cd', 'DROP ce'], unchecked: [] }],
      },
    })
    expect(await screen.findByRole('heading', { name: '중복 인덱스 1개를 정리할 수 있습니다' })).toBeTruthy()
    expect(screen.getByText(/최근 측정에서 이 인덱스를 쓴 쿼리: 주문 항목/)).toBeTruthy()
    expect(screen.getByRole('link', { name: /샌드박스에서 먼저 시험하기/ }).getAttribute('href')).toBe('/simulate?ddl=HIDE%20a')
    expect(screen.getByRole('button', { name: '지우는 DDL 복사' })).toBeTruthy()
    expect(screen.getByRole('button', { name: 'idx_old 되돌리기 복사' })).toBeTruthy()
    expect(await screen.findByRole('heading', { name: '쓰인 기록 없음: items.idx_z' })).toBeTruthy()
    expect(screen.getByRole('heading', { name: '합칠 수 있는 후보: items.idx_cd + idx_ce' })).toBeTruthy()
    expect(screen.getByText(/아래 결과는 틀릴 수 있습니다/)).toBeTruthy()
    expect(screen.getByText('복제본의 통계도 확인하세요.')).toBeTruthy()
  })

  it('통합 후보를 실측한 결과가 느려지면 후보에 표시한다', async () => {
    const trial = { id: 1, kind: 'DDL', ddl: 'CREATE cde;\nDROP cd;\nDROP ce', status: 'DONE', finishedAt: '2026-01-02T00:00:00', notes: [],
      impacts: [{ queryId: 7, name: '주문 조회', status: 'FAIL', reasons: [], beforeMs: 1, afterMs: 9, beforeRows: 1, afterRows: 900 }] }
    const calls = renderApp('/indexes', {
      'GET /schema/indexes': [],
      'GET /schema/index-usage': {
        unavailable: null, since: null, recent: true, caution: '', unused: [],
        merges: [{ table: 'items', indexes: [{ name: 'idx_cd', columns: ['c', 'd'], reads: 3 }, { name: 'idx_ce', columns: ['c', 'e'], reads: 1 }], columns: ['c', 'd', 'e'], createDdl: 'CREATE cde', dropDdls: ['DROP cd', 'DROP ce'], unchecked: ['idx_ce'] }],
      },
      'GET /experiments?kind=DDL': [trial],
      'POST /experiments/ddl': [202, { ...trial, status: 'PENDING' }],
    })
    expect(await screen.findByText('합치면 감시 쿼리 1개 가운데 1개가 느려집니다.')).toBeTruthy()
    expect(screen.getByText('느려짐')).toBeTruthy()
    expect(screen.getByText(/idx_ce을\(를\) 쓰는 감시 쿼리가 없어/)).toBeTruthy()
    await userEvent.click(screen.getByRole('button', { name: '샌드박스에서 실측' }))
    await waitFor(() => expect(calls).toContainEqual(['POST /experiments/ddl', { ddl: trial.ddl }]))
  })

  it('통계를 못 읽으면 이유를 보여준다', async () => {
    renderApp('/indexes', {
      'GET /schema/indexes': [],
      'GET /schema/index-usage': { unavailable: '사용 통계를 읽을 권한이 없습니다.', since: null, recent: true, caution: '', unused: [], merges: [] },
    })
    expect(await screen.findByText('사용 통계를 읽을 권한이 없습니다.')).toBeTruthy()
  })
})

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

describe('미리 시험하기', () => {
  const done = {
    id: 1, kind: 'DDL', ddl: 'DROP INDEX a ON orders', factor: null, status: 'DONE', notes: ['20개만 측정했습니다.'], message: null,
    indexSizeBytes: -5 * 1024 * 1024, writeBeforeMs: null, writeAfterMs: null, finishedAt: '2026-12-22T10:00:00',
    impacts: [{ queryId: 2, name: '최근 주문', status: 'FAIL', beforeMs: 1, afterMs: null, beforeRows: 10, afterRows: null, reasons: ['쿼리를 실행하지 못했습니다'] }],
  }

  it('링크로 받은 DDL을 시험하고 영향을 보여준다', async () => {
    let polls = 0
    const calls = renderApp('/simulate?ddl=DROP%20INDEX%20a%20ON%20orders', {
      'GET /experiments?kind=DDL': () => {
        polls += 1
        return [[], [{ ...done, status: 'RUNNING', impacts: null }]][polls - 1] ?? [done]
      },
      'POST /experiments/ddl': [202, { ...done, status: 'PENDING' }],
    })
    await userEvent.click(await screen.findByRole('button', { name: '영향 시험하기' }))
    expect((await screen.findByRole('button', { name: '시험 중' })).disabled).toBe(true)
    const row = await screen.findByRole('row', { name: /최근 주문/ }, { timeout: 3000 })
    expect(within(row).getByText('실패')).toBeTruthy()
    expect(screen.getByText('5.0 MB 줄어듦')).toBeTruthy()
    expect(screen.getByText('20개만 측정했습니다.')).toBeTruthy()
    expect(calls).toContainEqual(['POST /experiments/ddl', { ddl: 'DROP INDEX a ON orders' }])
  })

  it('데이터 증가는 배수를 숫자로 보낸다', async () => {
    const calls = renderApp('/simulate?kind=GROWTH', { 'GET /experiments?kind=GROWTH': [], 'POST /experiments/growth': [409, { detail: '진행 중' }] })
    await userEvent.click(await screen.findByRole('button', { name: '늘려서 측정하기' }))
    expect((await screen.findByRole('alert')).textContent).toContain('진행 중')
    expect(calls).toContainEqual(['POST /experiments/growth', { factor: 5 }])
  })
})

describe('화면 받기와 폴링', () => {
  it('화면 조각을 받지 못하면 새로고침을 안내한다', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {})
    const Missing = lazy(() => Promise.reject(new TypeError('Failed to fetch dynamically imported module')))
    render(<PageBoundary><Missing /></PageBoundary>)
    expect((await screen.findByRole('alert')).textContent).toContain('새 버전이 배포')
    expect(screen.getByRole('button', { name: '새로고침' })).toBeTruthy()
  })

  it('작업이 길어지거나 오류가 나면 천천히 묻고, 끝나면 멈춘다', () => {
    const now = vi.spyOn(Date, 'now').mockReturnValue(0)
    const interval = pollWhile((data) => data.running)
    const ask = (running, error = null) => interval({ state: { data: { running }, error } })
    const first = ask(true)
    expect(first).toBeGreaterThanOrEqual(800)
    expect(first).toBeLessThanOrEqual(1200)
    expect(ask(true)).toBe(first)
    expect(ask(true, new Error('429'))).toBeGreaterThan(first)
    now.mockReturnValue(60_000)
    expect(ask(true)).toBeGreaterThan(first)
    expect(ask(false)).toBe(false)
    expect(ask(true)).toBe(first)
  })
})

describe('SQL 줄바꿈', () => {
  it('절마다 줄을 바꾸고 괄호 안과 문자열은 그대로 둔다', () => {
    expect(breakLines("SELECT a, (SELECT 1 FROM t) FROM x LEFT JOIN y ON y.a = x.a WHERE b = 'it''s FROM here' ORDER BY a LIMIT 1"))
      .toBe("SELECT a, (SELECT 1 FROM t)\nFROM x\nLEFT JOIN y ON y.a = x.a\nWHERE b = 'it''s FROM here'\nORDER BY a\nLIMIT 1")
    expect(breakLines('SELECT 1\nFROM t')).toBe('SELECT 1\nFROM t')
  })
})

describe('리포트', () => {
  it('검증한 수정안만 실측값과 함께 싣는다', () => {
    const report = buildReport(
      { name: '느린 쿼리' },
      {
        sql: 'SELECT 1',
        baseline: measurement(ref, 0.2, 10), current: measurement(scan, 50, 200000), missingIndexes: [],
        check: { status: 'FAIL', reasons: ['행이 늘었습니다.'], timeRatio: 250, rowsRatio: 20000 },
      },
      [
        suggestion({
          verification: {
            status: 'VERIFIED', before: measurement(scan, 50, 200000), after: measurement(ref, 0.2, 10), timeImprovementPct: 99.6,
            rowsImprovementPct: 99.995, impacts: [{ name: '이웃 쿼리', status: 'WARN' }, { name: '멀쩡한 쿼리', status: 'OK' }],
          },
        }),
        suggestion({ ddl: 'CREATE INDEX unverified ON orders (id)' }),
      ],
    )
    expect(report).toContain('## 실패: 느린 쿼리')
    expect(report).toContain('| 조회 행 수 | 10 | 200,000 | 20,000배 |')
    expect(report).toContain('시간 50.0 ms → 0.20 ms (99.6% 감소)')
    expect(report).toContain('느려진 다른 쿼리: 이웃 쿼리\n')
    expect(report).not.toContain('unverified')
  })
})
