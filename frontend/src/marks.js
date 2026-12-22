const escape = (text) => text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')

/** 공백과 백틱이 달라도 같은 식으로 본다. */
const loosely = (text) => new RegExp(text.match(/\w+|[^\s\w`]/g).map(escape).join('[\\s`]*'), 'gi')

const BY_CODE = {
  DEEP_OFFSET: /\bLIMIT\s+\S+(\s*,\s*\S+|\s+OFFSET\s+\S+)/gi,
  VARIABLE_OFFSET: /\bLIMIT\s+\S+(\s*,\s*\S+|\s+OFFSET\s+\S+)/gi,
  ORDER_BY_RAND: /\bORDER\s+BY\s+RAND\s*\(\s*\)/gi,
  SELECT_LARGE_COLUMNS: /\bSELECT\s+(\w+\.)?\*/gi,
  REPEATED_SUBQUERY: /\(\s*SELECT\b[^()]*(\([^()]*\)[^()]*)*\)/gi,
}

/** 쿼리에서 문제가 되는 부분의 [시작, 끝]. 겹치지 않게 앞에서부터 준다. */
export function findMarks(sql, { code, reason, ddl }) {
  const ranges = []
  const add = (pattern, from = 0) => {
    for (const match of sql.slice(from).matchAll(pattern)) ranges.push([from + match.index, from + match.index + match[0].length])
  }
  if (BY_CODE[code]) add(BY_CODE[code])
  const columns = ddl?.match(/^CREATE INDEX .*\((.+)\)$/)?.[1].match(/`[^`]+`/g)?.map((name) => name.slice(1, -1))
  if (columns) {
    // 고르는 컬럼이 아니라 조건과 정렬에 쓴 자리만 표시한다
    const from = sql.search(/\b(WHERE|ON|ORDER\s+BY|GROUP\s+BY)\b/i)
    if (from >= 0) add(new RegExp(`(\`?\\w+\`?\\.)?\`?\\b(${columns.map(escape).join('|')})\\b\`?`, 'gi'), from)
  } else {
    for (const [, expression] of reason.matchAll(/`([^`]+)`/g)) add(loosely(expression))
  }
  return ranges.toSorted((a, b) => a[0] - b[0]).filter(([start], index, all) => index === 0 || start >= all[index - 1][1])
}
