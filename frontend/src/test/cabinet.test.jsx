import { screen, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { drawerOfFinding, drawersOf, drawersOfPlan, homeTable, indexOfDdl, toCabinets, toPages, withSlot } from '../cabinet/model.js'
import { renderApp } from './renderApp.jsx'

const index = (name, columns, usedBy = []) => ({ name, unique: false, columns, usedBy, coveredBy: null, cleanup: null })
const table = (name, overrides) => ({ table: name, estimatedRows: 10, indexes: [index('PRIMARY', ['id'])], hidden: [], queries: [], scannedBy: [], missing: [], ...overrides })
const orders = table('orders', {
  estimatedRows: 200000, queries: ['최근 주문', '합계'], scannedBy: ['합계'],
  indexes: [index('idx_no', ['order_no']), index('PRIMARY', ['id']), index('idx_created', ['created_at'], ['최근 주문'])],
  missing: [{ name: 'idx_user', columns: ['user_id'], queries: ['최근 주문'] }],
})
const users = table('users', { indexes: [index('PRIMARY', ['id'], ['합계'])], queries: ['합계'] })

describe('인덱스 캐비닛', () => {
  it('PRIMARY를 맨 아래에, 사라진 인덱스를 맨 위 빈 자리로 둔다', () => {
    const [first] = toCabinets([users, orders], ['최근 주문'])
    expect(first.drawers.map(({ name, gone }) => [name, gone])).toEqual([['PRIMARY', false], ['idx_created', false], ['idx_no', false], ['idx_user', true]])
  })

  it('서랍이 많으면 쓰지 않는 인덱스부터 빼고 몇 개인지 남긴다', () => {
    const many = Array.from({ length: 9 }, (_, i) => index(`idx_${i}`, ['a'], i === 8 ? ['합계'] : []))
    const [cabinet] = toCabinets([table('t', { indexes: [index('PRIMARY', ['id']), ...many], missing: [{ name: 'gone', columns: ['b'], queries: ['합계'] }] })])
    expect(cabinet.drawers).toHaveLength(6)
    expect(cabinet.hiddenCount).toBe(5)
    expect(cabinet.drawers.map(({ name }) => name)).toEqual(expect.arrayContaining(['PRIMARY', 'idx_8', 'gone']))
  })

  it('느려진 쿼리의 테이블을 첫 묶음에 둔다', () => {
    const pages = toPages(toCabinets([...['a', 'b', 'c', 'd', 'e'].map((name) => table(name)), orders], ['최근 주문']))
    expect(pages.map((page) => page.length)).toEqual([4, 2])
    expect(pages[0].at(-1).table).toBe('orders')
  })

  it('쿼리마다 가장 관계가 깊은 테이블과 읽는 서랍을 찾는다', () => {
    const cabinets = toCabinets([users, orders])
    expect(homeTable(cabinets, '최근 주문')).toBe('orders')
    expect(homeTable(cabinets, '합계')).toBe('orders')
    expect(homeTable(cabinets, '없는 쿼리')).toBeUndefined()
    expect(drawersOf(cabinets, '합계')).toEqual({ 'orders.PRIMARY': 1.55, 'users.PRIMARY': 0.55 })
    expect(drawersOfPlan(cabinets, [{ table: 'o', key: 'idx_no' }, { table: 'x', key: 'PRIMARY' }, { table: 'u', key: null }])).toEqual({ 'orders.idx_no': 0.55 })
  })

  it('진단 문제를 그 문제에 나온 인덱스의 서랍에 붙이고, 없으면 PRIMARY에 붙인다', () => {
    const cabinets = toCabinets([users, orders])
    const finding = { table: 'orders', title: '겹치는 인덱스', reason: '`idx_no`가 겹칩니다.', ddl: null }
    expect(drawerOfFinding(cabinets, finding).key).toBe('orders.idx_no')
    expect(drawerOfFinding(cabinets, { ...finding, reason: '' }).key).toBe('orders.PRIMARY')
    expect(drawerOfFinding(cabinets, { ...finding, table: 'logs' })).toBeNull()
  })

  it('수정안의 DDL이 만들 자리를 비워 두고, 이미 빈 자리가 있으면 더하지 않는다', () => {
    const made = indexOfDdl('CREATE INDEX `idx_a` ON `users` (`email`, `name`);')
    expect(made).toEqual({ name: 'idx_a', table: 'users', columns: ['email', 'name'], key: 'users.idx_a' })
    expect(indexOfDdl('CREATE INDEX "idx_a" ON "users" ("name", "email" text_pattern_ops)'))
      .toEqual({ name: 'idx_a', table: 'users', columns: ['name', 'email'], key: 'users.idx_a' })
    expect(withSlot([users], made)[0].missing).toHaveLength(1)
    expect(withSlot([orders], indexOfDdl('CREATE INDEX `idx_user` ON `orders` (`user_id`)'))[0]).toBe(orders)
    expect(indexOfDdl('ALTER TABLE `t` DROP INDEX `a`')).toBeNull()
  })

  it('그림을 그리지 못해도 테이블별 쿼리와 사라진 인덱스를 글로 보여준다', async () => {
    const query = (id, name, state) => ({ id, name, state, timeRatio: 1, rowsRatio: 1, reasons: [], checkedAt: 'x', baselineMs: 1, history: [{ status: state, execTimeMs: 50, rowsExamined: 1, checkedAt: 'x' }] })
    renderApp('/', {
      'GET /dashboard/summary': { ok: 1, warn: 0, fail: 1, unchecked: 0, queries: [query(1, '합계', 'OK'), query(2, '최근 주문', 'FAIL')], fixes: [] },
      'GET /schema/indexes': [users, orders],
    })
    const column = await screen.findByRole('region', { name: 'orders' })
    expect(within(column).getByText('사라진 인덱스 idx_user')).toBeTruthy()
    expect(within(column).getAllByRole('link').map((link) => link.getAttribute('href'))).toEqual(['/queries/2', '/queries/1'])
    expect(within(screen.getByRole('region', { name: 'users' })).getByText('감시 쿼리가 없습니다.')).toBeTruthy()
  })
})
