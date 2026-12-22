import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { api } from '../api/client.js'
import { findingIcon, SEVERITIES } from '../findings.js'
import { formatCount, formatMs, formatRatio } from '../format.js'
import { STATES } from '../states.js'
import CheckStrip from './CheckStrip.jsx'
import Icon from './Icon.jsx'
import { Badge } from './StateBadge.jsx'

const SHOWN = 3

function Reading({ stats }) {
  if (!(stats?.avgRowsExamined > 0)) return null
  return <p className="figure">{formatCount(Math.round(stats.avgRowsExamined))}행<span>읽고 {formatCount(Math.round(stats.avgRowsSent))}행을 돌려줍니다</span></p>
}

/** 좁은 칸에서도 테이블과 컬럼이 보이게 인덱스 이름을 뺀다. 그대로 실행할 문장은 진단 화면에 있다. */
const shorten = (ddl) => ddl?.replace(/^CREATE INDEX `[^`]+` ON (.+)$/, '인덱스 추가: $1').replaceAll('`', '')

/** 느려진 쿼리와 최근 진단의 심각한 문제를 합쳐 지금 고칠 것만 고른다. slow는 심한 것부터 */
export default function NextActions({ slow }) {
  const recent = useQuery({ queryKey: ['diagnoses'], queryFn: api.diagnoses })
  const latest = recent.data?.[0]
  const diagnosis = useQuery({ queryKey: ['diagnosis', String(latest?.id)], queryFn: () => api.diagnosis(latest.id), enabled: Boolean(latest) })
  // 진단 문제가 밀려나지 않게 느려진 쿼리는 두 개까지만 먼저 놓는다
  const urgent = (diagnosis.data?.report.findings ?? []).map((finding, index) => ({ finding, index })).filter(({ finding }) => finding.severity === 'HIGH')
  const queries = slow.slice(0, Math.max(SHOWN - urgent.length, 2))
  const findings = urgent.slice(0, SHOWN - queries.length)
  if (queries.length + findings.length === 0 && !recent.data) return null

  return (
    <section>
      <div className="row">
        <h2>지금 고칠 것</h2>
        {latest && <Link to={`/diagnose/${latest.id}`}>최근 진단 전체 보기</Link>}
      </div>
      <ul className="actions-list">
        {queries.map((query) => (
          <li key={query.id}>
            <p className="kind-row"><Badge {...STATES[query.state]} /><Icon name="slow" /></p>
            <h3><Link to={`/queries/${query.id}`}>{query.name} 고치기</Link></h3>
            {query.timeRatio != null && (
              <div className="slow">
                <p className="figure">{formatRatio(query.timeRatio)}<span>{formatMs(query.baselineMs)}에서 {formatMs(query.history.at(-1)?.execTimeMs)}로</span></p>
                <CheckStrip history={query.history} baselineMs={query.baselineMs} />
              </div>
            )}
          </li>
        ))}
        {findings.map(({ finding, index }) => (
          <li key={index}>
            <p className="kind-row"><Badge {...SEVERITIES[finding.severity]} /><Icon name={findingIcon(finding)} /></p>
            <h3><Link to={`/diagnose/${latest.id}?f=${index}`}>{finding.title}</Link></h3>
            <Reading stats={finding.places[0]?.stats} />
            <code>{shorten(finding.ddl) ?? finding.places[0]?.sql}</code>
          </li>
        ))}
        {!latest && recent.data && (
          <li>
            <h3><Link to="/diagnose">프로젝트나 DB 전체 진단하기</Link></h3>
            <p>등록하지 않은 쿼리에도 느린 조회와 빠진 인덱스가 있을 수 있습니다.</p>
          </li>
        )}
        {latest && diagnosis.data && queries.length + findings.length === 0 && <li><h3>급한 문제가 없습니다</h3><p>느려진 쿼리도, 최근 진단의 심각한 문제도 없습니다.</p></li>}
      </ul>
    </section>
  )
}
