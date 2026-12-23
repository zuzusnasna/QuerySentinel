/** 한 화면에 놓는 캐비닛 수. 아래 목록의 칸 수와 같다 */
export const PER_PAGE = 4
/** 캐비닛 하나에 그리는 서랍 수. 넘으면 쓰지 않는 인덱스부터 뺀다 */
export const MAX_DRAWERS = 6

const keyOf = (table, index) => `${table}.${index}`
const primaryOf = ({ drawers }) => drawers.find(({ name }) => name === 'PRIMARY') ?? drawers[0]

/** 서버가 준 테이블 하나를 캐비닛으로 바꾼다. 서랍은 아래부터 PRIMARY, 나머지 인덱스, 사라진 인덱스 순서다. */
function toCabinet({ table, estimatedRows, indexes, missing = [], queries = [], scannedBy = [] }) {
  const all = [
    ...indexes.map(({ name, columns, usedBy }) => ({ name, columns, usedBy, gone: false }))
      .toSorted((a, b) => (b.name === 'PRIMARY') - (a.name === 'PRIMARY') || a.name.localeCompare(b.name)),
    ...missing.map(({ name, columns, queries: usedBy }) => ({ name, columns, usedBy, gone: true })),
  ]
  // 기본 키가 없는 테이블에도 행이 든 서랍은 있어야 한다
  if (!all.some(({ name }) => name === 'PRIMARY')) all.unshift({ name: table, columns: ['인덱스 없음'], usedBy: [], gone: false })
  const kept = new Set(all.toSorted((a, b) => weight(b) - weight(a)).slice(0, MAX_DRAWERS))
  return {
    table, rows: estimatedRows, queries, scannedBy, hiddenCount: all.length - kept.size,
    drawers: all.filter((each) => kept.has(each)).map((each) => ({ ...each, key: keyOf(table, each.name) })),
  }

  function weight(drawer) {
    if (drawer === all[0]) return 3
    if (drawer.gone) return 2
    return drawer.usedBy.length > 0 ? 1 : 0
  }
}

/** 느려진 쿼리가 있는 테이블, 감시 쿼리가 있는 테이블, 나머지 순서로 놓는다. */
export function toCabinets(tables, urgent = []) {
  const rank = ({ table, queries = [] }) => (urgent.includes(table) || queries.some((name) => urgent.includes(name)) ? 0 : queries.length ? 1 : 2)
  return tables.toSorted((a, b) => rank(a) - rank(b)).map(toCabinet)
}

/** 한 화면에 놓을 묶음으로 나눈다. 왼쪽 위에 제목이 놓이므로 낮은 캐비닛을 왼쪽에 둔다. */
export function toPages(cabinets) {
  const pages = []
  for (let i = 0; i < cabinets.length; i += PER_PAGE) {
    pages.push(cabinets.slice(i, i + PER_PAGE).toSorted((a, b) => a.drawers.length - b.drawers.length))
  }
  return pages
}

/** 쿼리 이름마다 가장 관계가 깊은 테이블 하나를 정한다: 인덱스가 사라진 곳, 전체를 읽는 곳, 인덱스를 쓰는 곳 순서 */
export function homeTable(cabinets, name) {
  const has = (test) => cabinets.find((cabinet) => cabinet.drawers.some((drawer) => drawer.usedBy.includes(name) && test(drawer)))
  return (has(({ gone }) => gone) ?? cabinets.find(({ scannedBy }) => scannedBy.includes(name))
    ?? has(({ gone }) => !gone) ?? cabinets.find(({ queries }) => queries.includes(name)))?.table
}

/** 쿼리가 읽는 서랍 → 얼마나 열지. 테이블 전체를 읽으면 PRIMARY를 끝까지 연다. */
export function drawersOf(cabinets, name, fullIndexes = []) {
  const open = {}
  for (const cabinet of cabinets) {
    for (const { key, name: index, usedBy, gone } of cabinet.drawers) {
      if (!gone && usedBy.includes(name)) open[key] = fullIndexes.includes(index) ? 1.55 : 0.55
    }
    if (cabinet.scannedBy.includes(name)) open[primaryOf(cabinet).key] = 1.55
  }
  return open
}

/** 진단에서 찾은 문제를 붙일 서랍. 문제에 나온 인덱스를 찾고, 없으면 테이블 자체인 맨 아래 서랍이다. */
export function drawerOfFinding(cabinets, { table, ddl, title, reason }) {
  const cabinet = cabinets.find((each) => each.table === table)
  if (!cabinet) return null
  const words = new Set([ddl, title, reason].join(' ').match(/[\w$]+/g))
  return cabinet.drawers.find((drawer) => drawer.name !== 'PRIMARY' && drawer.name !== table && words.has(drawer.name)) ?? primaryOf(cabinet)
}

/** CREATE INDEX 문이 만들 인덱스. 다른 문장이면 null */
export function indexOfDdl(ddl) {
  const found = /^CREATE\s+(?:UNIQUE\s+)?INDEX\s+[`"]?([^\s`"]+)[`"]?\s+ON\s+[`"]?([^\s`"(]+)[`"]?\s*\((.*)\)\s*;?\s*$/is.exec(ddl ?? '')
  return found && { name: found[1], table: found[2], columns: found[3].replace(/[`"]|\s+(?:text|bpchar)_pattern_ops/g, '').split(',').map((each) => each.trim()), key: keyOf(found[2], found[1]) }
}

/** 수정안이 만들 인덱스의 자리를 비워 둔다. 이미 있거나 사라진 자리가 있으면 그대로 둔다. */
export function withSlot(tables, index) {
  return tables.map((each) => {
    if (!index || each.table !== index.table || [...each.indexes, ...(each.missing ?? [])].some(({ name }) => name === index.name)) return each
    return { ...each, missing: [...(each.missing ?? []), { name: index.name, columns: index.columns, queries: [] }] }
  })
}

/** 실행 계획이 쓰는 서랍. 이름이 같은 인덱스가 여러 테이블에 있으면 계획의 테이블 이름으로 가린다. */
export function drawersOfPlan(cabinets, plan) {
  const open = {}
  for (const { table, key } of plan) {
    const found = cabinets.filter(({ drawers }) => key && drawers.some(({ name }) => name === key))
    const cabinet = found.find((each) => each.table === table) ?? (found.length === 1 ? found[0] : null)
    if (cabinet) open[keyOf(cabinet.table, key)] = 0.55
  }
  return open
}
