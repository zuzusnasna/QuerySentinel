import { Link } from 'react-router'
import { useCanEdit } from '../api/useSession.js'
import { findingIcon, SEVERITIES } from '../findings.js'
import { formatCount, formatMs } from '../format.js'
import CodeBlock from './CodeBlock.jsx'
import Icon from './Icon.jsx'
import RowField from './RowField.jsx'
import SandboxTrial from './SandboxTrial.jsx'
import { Badge } from './StateBadge.jsx'

/** 인덱스를 못 써서 테이블을 처음부터 끝까지 읽는 문제 */
const READS_ALL = ['MISSING_INDEX', 'FUNCTION_ON_COLUMN', 'IMPLICIT_CONVERSION', 'LEADING_WILDCARD', 'ORDER_BY_RAND', 'UNBOUNDED_READ']

/** 문제 하나를 원인, 고치는 방법, 실측 순서로 보여준다. connected는 연결된 DB에 있는 테이블이라 시험하고 감시할 수 있는지. */
export default function FindingDetail({ finding, connected, headingRef }) {
  const { severity, title, table, reason, fix, ddl, rewrittenSql, places, placeCount } = finding
  const canEdit = useCanEdit()
  const [worst, ...others] = places.toSorted((a, b) => (b.stats?.totalMs ?? 0) - (a.stats?.totalMs ?? 0))
  return (
    <article className="finding">
      <header>
        <p className="row start"><Badge {...SEVERITIES[severity]} />{table && <code>{table}</code>}</p>
        <h2 ref={headingRef} tabIndex={-1}><span className="kind"><Icon name={findingIcon(finding)} /></span>{title}</h2>
      </header>
      <Reading finding={finding} stats={worst?.stats} />
      <section>
        <h3>원인</h3>
        <p className="prose">{withCode(reason)}</p>
        {worst && (
          <>
            <CodeBlock label={where(worst)} code={worst.sql} problem={finding} />
            <Usage place={worst} watch={canEdit && connected} />
          </>
        )}
      </section>
      <section>
        <h3>고치는 방법</h3>
        <p className="prose">{withCode(fix)}</p>
        {ddl && <CodeBlock label="실행할 SQL" code={`${ddl};`} />}
        {rewrittenSql && <CodeBlock label="바꿔 쓸 쿼리" code={`${rewrittenSql};`} />}
        {ddl && connected && canEdit && <SandboxTrial key={ddl} ddl={ddl} />}
      </section>
      {others.length > 0 && (
        <section>
          <h3>같은 문제가 있는 다른 쿼리 {formatCount(placeCount - 1)}개</h3>
          <ul className="places">
            {others.map((place) => (
              <li key={`${where(place)} ${place.sql}`}>
                <strong>{where(place)}</strong>
                <code>{place.sql}</code>
                <Usage place={place} watch={canEdit && connected} />
              </li>
            ))}
          </ul>
          {placeCount > places.length && <p className="muted">{places.length}개까지만 보입니다.</p>}
        </section>
      )}
    </article>
  )
}

/** 실행 통계가 있으면 실측으로, 없으면 테이블 크기로 얼마나 읽는지 그린다. 둘 다 모르면 그리지 않는다. */
function Reading({ finding: { code, tableRows }, stats }) {
  if (stats?.avgRowsExamined > 0) {
    return (
      <figure className="reading">
        <figcaption><strong>{formatCount(Math.round(stats.avgRowsExamined))}행</strong>을 읽고 <strong>{formatCount(Math.round(stats.avgRowsSent))}행</strong>을 돌려줍니다 <span className="muted">실행 통계의 평균</span></figcaption>
        <RowField read={stats.avgRowsExamined} returned={stats.avgRowsSent} />
      </figure>
    )
  }
  if (!tableRows || !READS_ALL.includes(code)) return null
  return (
    <figure className="reading">
      <figcaption>실행할 때마다 <strong>약 {formatCount(tableRows)}행</strong>을 모두 읽습니다 <span className="muted">테이블 크기로 추정</span></figcaption>
      <RowField read={tableRows} />
    </figure>
  )
}

function Usage({ place: { source, sql, stats }, watch }) {
  const registrable = watch && !source.startsWith('감시 쿼리') && /^[(\s]*(SELECT|WITH)\b/i.test(sql)
  if (!stats && !registrable) return null
  return (
    <p className="row start">
      {stats && <span className="muted">{formatCount(stats.calls)}번 실행, 평균 {formatMs(stats.avgMs)}, 합계 {formatMs(stats.totalMs)}</span>}
      {registrable && <Link to={`/queries?sql=${encodeURIComponent(sql)}`}>감시 쿼리로 등록하기</Link>}
    </p>
  )
}

const where = ({ source, line }) => (line > 0 ? `${source}:${line}` : source)

/** 서버가 `로 감싼 부분을 코드로 보인다. */
function withCode(text) {
  return text.split('`').map((part, index) => (index % 2 ? <code key={index}>{part}</code> : part))
}
