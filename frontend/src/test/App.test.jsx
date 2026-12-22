import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { describe, expect, it, vi } from 'vitest'
import App from '../App.jsx'

const HEALTH = { tool: 'UP', target: 'UP', sandbox: 'DOWN' }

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

/** routes: 'METHOD /path' → 응답 본문, 또는 [상태 코드, 본문]. 함수면 호출 때마다 평가한다. */
function renderApp(path, routes) {
  const calls = []
  vi.stubGlobal('fetch', async (url, { method, body }) => {
    const key = `${method} ${url.replace('/api', '')}`
    calls.push([key, body && JSON.parse(body)])
    let result = { 'GET /health/dependencies': HEALTH, ...routes }[key]
    if (result === undefined) throw new Error(`unexpected call: ${key}`)
    if (typeof result === 'function') result = result()
    const [status, data] = Array.isArray(result) && typeof result[0] === 'number' ? result : [200, result]
    return new Response(JSON.stringify(data), { status })
  })
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}><App /></MemoryRouter>
    </QueryClientProvider>,
  )
  return calls
}

describe('쿼리 상태', () => {
  it('실패한 쿼리를 맨 위에 이유와 함께 보여준다', async () => {
    renderApp('/', {
      'GET /dashboard/summary': {
        ok: 1, warn: 0, fail: 1, unchecked: 0,
        queries: [
          { id: 1, name: '정상 쿼리', state: 'OK', timeRatio: 1, rowsRatio: 1, reasons: [], checkedAt: null },
          { id: 2, name: '느린 쿼리', state: 'FAIL', timeRatio: 250, rowsRatio: 20000, reasons: ['전체 스캔으로 바뀜'], checkedAt: null },
        ],
      },
    })
    const rows = (await screen.findAllByRole('row')).slice(1)
    expect(within(rows[0]).getByText('실패')).toBeTruthy()
    expect(within(rows[0]).getByText('전체 스캔으로 바뀜')).toBeTruthy()
    expect(within(rows[0]).getByText('20,000배')).toBeTruthy()
    expect(await screen.findByText('샌드박스 DB 연결 안 됨')).toBeTruthy()
  })

  it('쿼리가 없으면 등록을 안내하고 점검 버튼을 막는다', async () => {
    renderApp('/', { 'GET /dashboard/summary': { ok: 0, warn: 0, fail: 0, unchecked: 0, queries: [] } })
    expect(await screen.findByText(/감시하는 쿼리가 없습니다/)).toBeTruthy()
    expect(screen.getByRole('button', { name: '전체 다시 점검' }).disabled).toBe(true)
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
      baseline: measurement(ref, 0.2, 10),
      current: measurement(scan, 50, 200000),
      check: { status: 'FAIL', reasons: ['조회 행 수가 늘었습니다.'], timeRatio: 250, rowsRatio: 20000, checkedAt: '2026-12-22T10:01:00' },
      missingIndexes: [{ name: 'idx_user', columns: ['user_id'] }],
    },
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
            timeImprovementPct: 99.6, rowsImprovementPct: 99.995, resultEquivalent: null, message: null,
          },
        })]
      },
    })
    await userEvent.click(await screen.findByRole('button', { name: '샌드박스에서 검증' }))
    expect((await screen.findByRole('button', { name: '샌드박스에서 검증 중' })).disabled).toBe(true)
    const result = await screen.findByRole('region', { name: '샌드박스 검증 결과' }, { timeout: 3000 })
    expect(within(result).getByText('99.6% 감소')).toBeTruthy()
    expect(within(result).getByText('99.9% 감소')).toBeTruthy()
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
      ['POST /queries', { name: '새 쿼리', sql: 'SELECT id FROM orders WHERE id = ?', params: [5] }],
      ['POST /queries/3/baseline', undefined],
    ])
  })

  it('파라미터가 JSON 배열이 아니면 보내지 않고 입력을 남긴다', async () => {
    const calls = renderApp('/queries', { 'GET /queries': [] })
    await fill('5')
    await waitFor(() => expect(screen.getByRole('alert').textContent).toContain('JSON 배열'))
    expect(calls.some(([key]) => key.startsWith('POST'))).toBe(false)
    expect(screen.getByLabelText('이름').value).toBe('새 쿼리')
  })
})
