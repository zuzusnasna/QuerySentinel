import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import StateBadge from '../components/StateBadge.jsx'
import { formatRatio, formatTime } from '../format.js'

const SEVERITY = ['FAIL', 'WARN', 'NOT_CHECKED', 'NO_BASELINE', 'OK']

export default function DashboardPage() {
  const summary = useQuery({ queryKey: ['summary'], queryFn: api.summary })
  const checkAll = useAction(api.checkAll)

  if (summary.isPending) return <Loading />
  if (summary.isError) return <ErrorMessage error={summary.error} onRetry={summary.refetch} />

  const { ok, warn, fail, unchecked, queries } = summary.data
  const sorted = queries.toSorted((a, b) => SEVERITY.indexOf(a.state) - SEVERITY.indexOf(b.state))
  const checkable = queries.some((query) => query.state !== 'NO_BASELINE')

  return (
    <>
      <div className="row">
        <h1>쿼리 상태</h1>
        <button type="button" className="primary" onClick={() => checkAll.mutate()} disabled={checkAll.isPending || !checkable}>
          {checkAll.isPending ? '점검 중' : '전체 다시 점검'}
        </button>
      </div>
      <ErrorMessage error={checkAll.error} />

      <dl className="tiles">
        <Tile label="실패" value={fail} tone="critical" icon="✕" />
        <Tile label="경고" value={warn} tone="warning" icon="!" />
        <Tile label="정상" value={ok} tone="good" icon="✓" />
        <Tile label="점검 안 됨" value={unchecked} tone="neutral" icon="–" />
      </dl>

      {queries.length === 0 ? (
        <p className="empty">감시하는 쿼리가 없습니다. <Link to="/queries">쿼리를 등록</Link>하면 여기에 상태가 표시됩니다.</p>
      ) : (
        <div className="table-scroll card">
          <table>
            <thead>
              <tr>
                <th scope="col">상태</th>
                <th scope="col">쿼리</th>
                <th scope="col" className="number">시간</th>
                <th scope="col" className="number">조회 행</th>
                <th scope="col">마지막 점검</th>
              </tr>
            </thead>
            <tbody>
              {sorted.map((query) => (
                <tr key={query.id}>
                  <td><StateBadge state={query.state} /></td>
                  <td className="name">
                    <Link to={`/queries/${query.id}`}>{query.name}</Link>
                    {query.reasons.map((reason) => <p key={reason} className="muted reason">{reason}</p>)}
                  </td>
                  <td className="number">{formatRatio(query.timeRatio)}</td>
                  <td className="number">{formatRatio(query.rowsRatio)}</td>
                  <td className="nowrap">{formatTime(query.checkedAt)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <p className="muted">시간과 조회 행은 기준 측정 대비 배율입니다.</p>
    </>
  )
}

function Tile({ label, value, tone, icon }) {
  return (
    <div className={`tile ${value > 0 ? tone : 'neutral'}`}>
      <dt><span className="badge-icon" aria-hidden="true">{icon}</span>{label}</dt>
      <dd>{value}</dd>
    </div>
  )
}
