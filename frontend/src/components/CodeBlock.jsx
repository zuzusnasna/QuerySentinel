import { breakLines } from '../sql.js'
import CopyButton from './CopyButton.jsx'

const KEYWORDS = /('(?:[^'\\]|\\.|'')*')|\b(SELECT|FROM|WHERE|JOIN|LEFT|INNER|ON|USING|AND|OR|NOT|IN|EXISTS|BETWEEN|LIKE|GROUP BY|ORDER BY|HAVING|LIMIT|OFFSET|AS|ASC|DESC|DISTINCT|UNION|CREATE|UNIQUE|INDEX|ALTER|TABLE|DROP|ADD|RENAME|MODIFY|COLUMN|VISIBLE|INVISIBLE|COALESCE|COUNT|SUM|AVG|MIN|MAX|IS|TRUE|NULL|ALL)\b/g

export default function CodeBlock({ label, code, sql = true }) {
  return (
    <div className="code-block">
      <div className="code-head">
        <span>{label}</span>
        <CopyButton text={code} name={`${label} 복사`} />
      </div>
      <pre>{sql ? highlight(breakLines(code)) : code}</pre>
    </div>
  )
}

/** 예약어는 굵게, 문자열은 색으로 구분한다. */
function highlight(code) {
  const parts = []
  let last = 0
  for (const match of code.matchAll(KEYWORDS)) {
    parts.push(code.slice(last, match.index))
    parts.push(match[1] ? <span key={match.index} className="string">{match[0]}</span> : <b key={match.index}>{match[0]}</b>)
    last = match.index + match[0].length
  }
  return [...parts, code.slice(last)]
}
