import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import { renderApp, session } from './renderApp.jsx'

const button = (name) => screen.getByRole('button', { name })

describe('느린 쿼리 가져오기', () => {
  const group = (sql, overrides) => ({
    sql, params: [], schema: 'shop', otherSchema: false, registeredId: null, registeredName: null, count: 3, totalMs: 9000, avgMs: 3000, maxMs: 4000, avgRows: 1000, ...overrides,
  })
  const log = {
    read: 20, notSelect: 4, unsupported: 1, truncated: true,
    groups: [
      group('SELECT id FROM a WHERE k = ? AND mail = ?', { params: [{ value: 7, masked: false, type: 'number' }, { value: null, masked: true, type: 'text' }] }),
      group('SELECT id FROM b'),
      group('SELECT id FROM c', { registeredId: 5, registeredName: '이미 있음' }),
      group('SELECT id FROM d', { schema: 'other', otherSchema: true }),
    ],
  }

  async function upload(routes) {
    const calls = renderApp('/queries/import', { 'POST /slow-log': log, ...routes })
    await userEvent.upload(await screen.findByLabelText(/^로그 파일/), new File(['# Time'], 'slow.log'))
    await userEvent.click(button('파일 읽기'))
    return calls
  }

  it('파일을 그대로 보내고, 고를 수 없는 쿼리는 이유를 보여준다', async () => {
    const calls = await upload()
    expect(await screen.findByText('쿼리 종류가 많아 일부를 뺐습니다.')).toBeTruthy()
    expect(calls.find(([key]) => key === 'POST /slow-log')[1]).toBeInstanceOf(File)
    expect(screen.getAllByRole('checkbox')).toHaveLength(2)
    expect(screen.getByRole('link', { name: '이미 있음 보기' })).toBeTruthy()
    expect(screen.getByText(/등록할 수 없습니다 \(other\)/)).toBeTruthy()
    expect(button(/^고른 쿼리 0개/).disabled).toBe(true)
  })

  it('가린 값을 채워야 보내고, 하나가 실패해도 나머지를 등록한다', async () => {
    let nameTaken = true
    const calls = await upload({
      'POST /queries': () => (nameTaken ? ((nameTaken = false), [409, { detail: '같은 이름이 있습니다.' }]) : [201, { id: 8, name: '둘째' }]),
      'POST /queries/8/baseline': {},
    })
    await userEvent.click(await screen.findByRole('checkbox', { name: '1번 쿼리 고르기' }))
    await userEvent.type(screen.getByLabelText('이름'), '첫째')
    await userEvent.click(button(/^고른 쿼리 1개/))
    expect(calls.some(([key]) => key === 'POST /queries')).toBe(false)

    await userEvent.type(screen.getByLabelText('2번째 값 (가려짐)'), 'a@b.c')
    await userEvent.click(screen.getByRole('checkbox', { name: '2번 쿼리 고르기' }))
    await userEvent.type(screen.getAllByLabelText('이름')[1], '둘째')
    await userEvent.click(button(/^고른 쿼리 2개/))

    expect(await screen.findByRole('link', { name: '둘째 보기' })).toBeTruthy()
    expect(screen.getByRole('alert').textContent).toBe('같은 이름이 있습니다.')
    expect(calls).toContainEqual(['POST /queries', { name: '첫째', sql: 'SELECT id FROM a WHERE k = ? AND mail = ?', params: [7, 'a@b.c'] }])
    // 등록된 쿼리는 다시 보내지 않는다
    expect(await screen.findByRole('button', { name: /^고른 쿼리 1개/ })).toBeTruthy()
  })

  it('50MB가 넘는 파일은 보내지 않는다', async () => {
    const calls = renderApp('/queries/import', {})
    const file = new File(['x'], 'slow.log')
    Object.defineProperty(file, 'size', { value: 50 * 1024 * 1024 + 1 })
    fireEvent.change(await screen.findByLabelText(/^로그 파일/), { target: { files: [file] } })
    fireEvent.submit(button('파일 읽기').closest('form'))
    expect((await screen.findByRole('alert')).textContent).toContain('50MB까지')
    expect(calls.some(([key]) => key === 'POST /slow-log')).toBe(false)
  })

  it('보기 권한에는 열리지 않는다', async () => {
    renderApp('/queries/import', { 'GET /session': session('VIEWER') })
    expect(await screen.findByText(/등록할 권한이 없습니다/)).toBeTruthy()
  })
})

describe('쿼리 운영', () => {
  const plan = [{ table: 'orders', accessType: 'ALL', key: null, rows: 200000, extra: null }]
  const measurement = { execTimeMs: 50, rowsExamined: 200000, plan, sampleCount: 5, measuredAt: '2026-12-22T10:00:00' }
  const comparison = {
    sql: 'SELECT 1', baseline: measurement, current: measurement, missingIndexes: [], mute: null,
    check: { status: 'FAIL', reasons: ['느려짐'], timeRatio: 9, rowsRatio: 1, checkedAt: '2026-12-22T10:01:00' },
  }
  const suggestion = (overrides) => ({
    id: 7, type: 'INDEX', ddl: 'CREATE INDEX `i` ON `orders` (`a`)', rationale: '이유', expectedImprovement: '예상', evidence: plan,
    guardStatus: 'PASSED', verification: null, predictedRows: 12, superseded: false, applied: null, ...overrides,
  })
  const applied = { appliedAt: '2026-12-22T11:00:00', appliedBy: 'lee', beforeMs: 50, beforeRows: 200000, afterMs: 5, afterRows: 10, timeImprovementPct: 90, rowsImprovementPct: 99.99 }
  const open = (routes) => renderApp('/queries/2', {
    'GET /queries/2': { id: 2, name: '느린 쿼리', warnMs: 100, failMs: null, owner: null },
    'GET /queries/2/comparison': comparison, 'GET /queries/2/history': [], 'GET /queries/2/suggestions': [], ...routes,
  })

  it('판정 기준을 비우면 null로 보내고 담당자를 저장한다', async () => {
    const calls = open({ 'PUT /queries/2/settings': {} })
    await userEvent.clear(await screen.findByLabelText('경고 기준 (ms)'))
    await userEvent.type(screen.getByLabelText('실패 기준 (ms)'), '300.5')
    await userEvent.type(screen.getByLabelText('담당자'), ' 결제팀 ')
    await userEvent.click(button('저장'))
    expect(await screen.findByText(/저장했습니다/)).toBeTruthy()
    expect(calls).toContainEqual(['PUT /queries/2/settings', { warnMs: null, failMs: 300.5, owner: '결제팀' }])
  })

  it('알림을 끄고 다시 켠다', async () => {
    let mute = null
    const calls = open({
      'GET /queries/2/comparison': () => ({ ...comparison, mute }),
      'PUT /queries/2/mute': () => (mute = { status: 'FAIL', until: '2026-12-25T10:00:00', by: 'kim' }),
      'DELETE /queries/2/mute': () => { mute = null; return [204] },
    })
    await userEvent.selectOptions(await screen.findByLabelText('알림을 끌 기간'), '3')
    await userEvent.click(button('알림 끄기'))
    await userEvent.click(await screen.findByRole('button', { name: '알림 다시 켜기' }))
    expect(await screen.findByRole('button', { name: '알림 끄기' })).toBeTruthy()
    expect(calls).toContainEqual(['PUT /queries/2/mute', { days: 3 }])
  })

  it('적용한 뒤 다시 잰 값을 예상과 나란히 보여준다', async () => {
    let ready = false
    let result = null
    open({
      'GET /queries/2/suggestions': () => [suggestion({ applied: result })],
      'POST /suggestions/7/applied': () => (ready ? (result = applied) : [409, { detail: '인덱스가 아직 없습니다.' }]),
    })
    await userEvent.click(await screen.findByRole('button', { name: '적용 후 효과 측정' }))
    expect((await screen.findByRole('alert')).textContent).toBe('인덱스가 아직 없습니다.')
    ready = true
    await userEvent.click(button('적용 후 효과 측정'))
    const rows = within(await screen.findByRole('table', { name: '적용 전후 실측과 예상' })).getAllByRole('row')
    expect(rows[1].textContent).toBe('조회 행200,0001099.9% 감소약 12')
    expect(rows[2].textContent).toBe('시간50.0 ms5.00 ms90.0% 감소-')
  })

  it('지난 수정안은 다시 검증하지 않는다', async () => {
    open({ 'GET /queries/2/suggestions': [suggestion({ superseded: true, applied })] })
    expect(await screen.findByRole('button', { name: '효과 다시 측정' })).toBeTruthy()
    expect(screen.queryByRole('button', { name: '샌드박스에서 검증' })).toBeNull()
  })

  it('보기 권한에는 결과만 보인다', async () => {
    open({ 'GET /session': session('VIEWER'), 'GET /queries/2/suggestions': [suggestion({ applied })] })
    expect(await screen.findByRole('table', { name: '적용 전후 실측과 예상' })).toBeTruthy()
    expect(screen.getByText('100 ms')).toBeTruthy()
    for (const name of ['효과 다시 측정', '알림 끄기', '저장']) expect(screen.queryByRole('button', { name })).toBeNull()
  })

  it('시험 알림이 실패하면 이유를 보여준다', async () => {
    let fail = true
    renderApp('/teams', {
      'GET /session': session('OPERATOR'),
      'GET /teams': [{ id: 1, name: '기본 팀', members: 1, isDefault: true, serverDatabase: true, connection: null, alertSet: false }, { id: 2, name: '결제', members: 1, isDefault: false, connection: null, alertSet: false }],
      'POST /teams/1/alert/test': () => (fail ? [409, { detail: '웹훅 주소가 없습니다.' }] : [204]),
    })
    const send = await screen.findByRole('button', { name: '기본 팀 시험 알림 보내기' })
    expect(screen.queryByRole('button', { name: '결제 시험 알림 보내기' })).toBeNull()
    await userEvent.click(send)
    expect((await screen.findByRole('alert')).textContent).toBe('웹훅 주소가 없습니다.')
    fail = false
    await userEvent.click(send)
    expect(await screen.findByText(/시험 알림을 보냈습니다/)).toBeTruthy()
    await waitFor(() => expect(screen.queryByRole('alert')).toBeNull())
  })
})
