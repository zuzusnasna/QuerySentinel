import { findMarks } from '../marks.js'
import { breakLines } from '../sql.js'
import CopyButton from './CopyButton.jsx'

const KEYWORDS = /('(?:[^'\\]|\\.|'')*')|\b(SELECT|FROM|WHERE|JOIN|LEFT|INNER|ON|USING|AND|OR|NOT|IN|EXISTS|BETWEEN|LIKE|GROUP BY|ORDER BY|HAVING|LIMIT|OFFSET|AS|ASC|DESC|DISTINCT|UNION|CREATE|UNIQUE|INDEX|ALTER|TABLE|DROP|ADD|RENAME|MODIFY|COLUMN|VISIBLE|INVISIBLE|COALESCE|COUNT|SUM|AVG|MIN|MAX|IS|TRUE|NULL|ALL)\b/g

/** problem을 주면 쿼리에서 그 문제가 있는 부분을 표시한다. */
export default function CodeBlock({ label, code, sql = true, problem }) {
  return (
    <div className="code-block">
      <div className="code-head">
        <span>{label}</span>
        <CopyButton text={code} name={`${label} 복사`} />
      </div>
      <pre>{!sql ? code : problem ? marked(breakLines(code), problem) : highlight(breakLines(code))}</pre>
    </div>
  )
}

function marked(code, problem) {
  const parts = []
  let last = 0
  for (const [start, end] of findMarks(code, problem)) {
    parts.push(<span key={last}>{highlight(code.slice(last, start))}</span>, <mark key={`mark ${start}`}>{highlight(code.slice(start, end))}</mark>)
    last = end
  }
  return [...parts, <span key={last}>{highlight(code.slice(last))}</span>]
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
