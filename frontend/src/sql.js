const CLAUSE = /^(UNION ALL|UNION|SELECT|FROM|LEFT JOIN|RIGHT JOIN|INNER JOIN|CROSS JOIN|JOIN|WHERE|GROUP BY|HAVING|ORDER BY|LIMIT)\b/i

/** 한 줄로 된 쿼리를 절마다 줄을 바꿔 읽기 쉽게 한다. 괄호 안과 문자열은 그대로 둔다. */
export function breakLines(sql) {
  if (sql.includes('\n') || !/^\s*(SELECT|WITH)\b/i.test(sql)) return sql
  let depth = 0
  let result = ''
  for (let i = 0; i < sql.length; i += 1) {
    const char = sql[i]
    if (char === "'" || char === '"' || char === '`') {
      const end = closingQuote(sql, i)
      result += sql.slice(i, end + 1)
      i = end
      continue
    }
    if (char === '(') depth += 1
    if (char === ')') depth -= 1
    if (char === ' ' && depth === 0 && CLAUSE.test(sql.slice(i + 1))) {
      const joined = /\b(LEFT|RIGHT|INNER|CROSS)$/i.test(result)
      result += joined ? ' ' : '\n'
    } else {
      result += char
    }
  }
  return result
}

function closingQuote(sql, start) {
  for (let i = start + 1; i < sql.length; i += 1) {
    if (sql[i] === '\\' && sql[start] !== '`') i += 1
    else if (sql[i] === sql[start]) return i
  }
  return sql.length - 1
}
