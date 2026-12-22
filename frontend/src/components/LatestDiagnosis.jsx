import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { api } from '../api/client.js'
import { SEVERITIES } from '../findings.js'
import { formatTime } from '../format.js'
import { Badge } from './StateBadge.jsx'

const SHOWN = 3

/** 가장 최근 진단에서 먼저 볼 문제. 진단한 적이 없으면 시작하는 곳을 알린다. */
export default function LatestDiagnosis() {
  const recent = useQuery({ queryKey: ['diagnoses'], queryFn: api.diagnoses })
  const latest = recent.data?.[0]
  const diagnosis = useQuery({ queryKey: ['diagnosis', String(latest?.id)], queryFn: () => api.diagnosis(latest.id), enabled: Boolean(latest) })
  if (!recent.data) return null
  if (!latest) {
    return (
      <section className="card invite">
        <h2>아직 등록하지 않은 쿼리에도 문제가 있을 수 있습니다</h2>
        <p>연결된 DB나 프로젝트를 통째로 분석해 느린 조회와 빠진 인덱스를 찾습니다.</p>
        <Link className="button primary" to="/diagnose">진단 시작하기</Link>
      </section>
    )
  }
  const findings = diagnosis.data?.report.findings ?? []
  return (
    <section className="card">
      <div className="row">
        <h2>최근 진단에서 찾은 문제</h2>
        <Link to={`/diagnose/${latest.id}`}>{findings.length > SHOWN ? `${findings.length}건 모두 보기` : '결과 보기'}</Link>
      </div>
      <p className="muted">{latest.name}, {formatTime(latest.createdAt)}</p>
      {diagnosis.data && findings.length === 0 && <p>찾은 문제가 없습니다.</p>}
      <ul className="brief">
        {findings.slice(0, SHOWN).map(({ severity, title, table }, index) => (
          <li key={index}><Badge {...SEVERITIES[severity]} /><span><strong>{title}</strong>{table && <code>{table}</code>}</span></li>
        ))}
      </ul>
    </section>
  )
}
