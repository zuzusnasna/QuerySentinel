import { Link } from 'react-router'
import { useCanEdit } from '../api/useSession.js'
import { SEVERITIES } from '../findings.js'
import { formatCount, formatMs } from '../format.js'
import CodeBlock from './CodeBlock.jsx'
import { Badge } from './StateBadge.jsx'

/** 진단에서 찾은 문제 하나: 무엇이, 왜, 어떻게 고치는지, 어디에 있는지. connected는 연결된 DB에 있는 테이블이라 시험하고 감시할 수 있는지. */
export default function FindingCard({ finding, open, connected }) {
  const { severity, title, table, reason, fix, ddl, rewrittenSql, places, placeCount } = finding
  return (
    <details className={`finding ${SEVERITIES[severity].tone}`} open={open}>
      <summary>
        <Badge {...SEVERITIES[severity]} />
        <h3>{title}</h3>
        {table && <code>{table}</code>}
        <span className="where">{summarize(places, placeCount)}</span>
        <code className="gist">{ddl ?? places[0]?.sql}</code>
      </summary>
      <div className="finding-body">
        <div className="split">
          <div><h4>왜 느린가</h4><p>{withCode(reason)}</p></div>
          <div><h4>이렇게 고칩니다</h4><p>{withCode(fix)}</p></div>
        </div>
        {ddl && (
          <>
            <CodeBlock label="실행할 SQL" code={`${ddl};`} />
            {connected && <p><Link to={`/simulate?ddl=${encodeURIComponent(ddl)}`}>적용하기 전에 샌드박스에서 시험하기</Link></p>}
          </>
        )}
        {rewrittenSql && <CodeBlock label="바꿔 쓸 쿼리" code={`${rewrittenSql};`} />}
        {places.length > 0 && <Places places={places} total={placeCount} connected={connected} />}
      </div>
    </details>
  )
}

function Places({ places, total, connected }) {
  const canEdit = useCanEdit()
  return (
    <div>
      <h4>이 문제가 있는 쿼리 {formatCount(total)}개</h4>
      <ul className="places">
        {places.map(({ source, line, sql, stats }) => (
          <li key={`${source}:${line} ${sql}`}>
            <p className="muted">
              {line > 0 ? `${source}:${line}` : source}
              {stats && `, ${formatCount(stats.calls)}번 실행, 평균 ${formatMs(stats.avgMs)}, 평균 ${formatCount(stats.avgRowsExamined)}행 읽음`}
            </p>
            <code>{sql}</code>
            {canEdit && connected && !source.startsWith('감시 쿼리') && /^[(\s]*(SELECT|WITH)\b/i.test(sql) && <Link to={`/queries?sql=${encodeURIComponent(sql)}`}>감시 쿼리로 등록하기</Link>}
          </li>
        ))}
      </ul>
      {total > places.length && <p className="muted">{places.length}개까지만 보입니다.</p>}
    </div>
  )
}

function summarize(places, total) {
  if (total === 0) return '스키마'
  const ms = places.reduce((sum, { stats }) => sum + (stats?.totalMs ?? 0), 0)
  return ms > 0 ? `쿼리 ${total}개, 합계 ${formatMs(ms)}` : `쿼리 ${total}개`
}

/** 서버가 `로 감싼 부분을 코드로 보인다. */
function withCode(text) {
  return text.split('`').map((part, index) => (index % 2 ? <code key={index}>{part}</code> : part))
}
