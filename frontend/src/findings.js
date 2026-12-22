export const SEVERITIES = {
  HIGH: { label: '심각', tone: 'fail' },
  MEDIUM: { label: '주의', tone: 'warn' },
  LOW: { label: '참고', tone: 'idle' },
}

/** 큰 수부터 "심각 3, 주의 1"처럼 쓴다. 없으면 null */
export function countLabel({ high, medium, low }) {
  const counts = [[high, 'HIGH'], [medium, 'MEDIUM'], [low, 'LOW']].filter(([count]) => count > 0)
  return counts.length ? counts.map(([count, key]) => `${SEVERITIES[key].label} ${count}`).join(', ') : null
}

/** 테이블마다 심각도별 문제 수를 센다. 문제가 많은 테이블부터 */
export function countByTable(findings) {
  const tables = new Map()
  for (const { table, severity } of findings) {
    if (!table) continue
    const counts = tables.get(table) ?? { HIGH: 0, MEDIUM: 0, LOW: 0 }
    counts[severity] += 1
    tables.set(table, counts)
  }
  return [...tables].map(([table, counts]) => ({ table, ...counts }))
    .toSorted((a, b) => b.HIGH - a.HIGH || b.MEDIUM - a.MEDIUM || b.LOW - a.LOW || a.table.localeCompare(b.table))
}

const ICONS = {
  MISSING_INDEX: 'missing', JOIN_WITHOUT_INDEX: 'missing', PARTIAL_INDEX: 'missing', REFERENCE_WITHOUT_INDEX: 'missing',
  FUNCTION_ON_COLUMN: 'function', IMPLICIT_CONVERSION: 'convert', LEADING_WILDCARD: 'wildcard', OR_WITHOUT_INDEX: 'branch',
  SORT_WITHOUT_INDEX: 'sort', ORDER_BY_RAND: 'shuffle', DEEP_OFFSET: 'pages', VARIABLE_OFFSET: 'pages',
  REPEATED_SUBQUERY: 'refresh', HEAVY_READ: 'funnel', UNBOUNDED_READ: 'funnel', SELECT_LARGE_COLUMNS: 'columns',
  REDUNDANT_INDEX: 'layers', MANY_INDEXES: 'layers', NO_PRIMARY_KEY: 'key',
}

/** 문제의 종류를 나타내는 그림 이름 */
export const findingIcon = ({ code }) => ICONS[code] ?? 'diagnose'
