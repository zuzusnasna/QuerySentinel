import { useQuery } from '@tanstack/react-query'
import { Link, useParams } from 'react-router'
import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { isInProgress } from '../api/verification.js'
import BeforeAfter from '../components/BeforeAfter.jsx'
import CodeBlock from '../components/CodeBlock.jsx'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import PlanTable from '../components/PlanTable.jsx'
import StateBadge from '../components/StateBadge.jsx'
import SuggestionCard from '../components/SuggestionCard.jsx'
import { formatCount, formatMs, formatRatio, formatTime } from '../format.js'

export default function QueryDetailPage() {
  const { id } = useParams()
  const query = useQuery({ queryKey: ['query', id], queryFn: () => api.query(id) })
  const comparison = useQuery({ queryKey: ['comparison', id], queryFn: () => api.comparison(id) })
  const check = useAction(() => api.check(id))
  const baseline = useAction(() => api.baseline(id))

  if (query.isPending || comparison.isPending) return <Loading />
  const loadError = query.error ?? comparison.error
  if (loadError) {
    return <ErrorMessage error={loadError} onRetry={() => { query.refetch(); comparison.refetch() }} />
  }

  const data = comparison.data
  const state = !data.baseline ? 'NO_BASELINE' : (data.check?.status ?? 'NOT_CHECKED')
  const busy = check.isPending || baseline.isPending

  function measureBaseline() {
    if (!data.baseline || window.confirm('지금 상태를 새 기준으로 삼습니다. 느려진 상태라면 회귀가 정상으로 보이게 됩니다. 계속할까요?')) {
      baseline.mutate()
    }
  }

  return (
    <>
      <p><Link to="/">← 쿼리 상태</Link></p>
      <div className="row">
        <h1>{query.data.name} <StateBadge state={state} /></h1>
        <div className="actions">
          <button type="button" onClick={measureBaseline} disabled={busy}>
            {baseline.isPending ? '측정 중' : data.baseline ? '기준 다시 측정' : '기준 측정'}
          </button>
          <button type="button" className="primary" onClick={() => check.mutate()} disabled={busy || !data.baseline}>
            {check.isPending ? '점검 중' : '다시 점검'}
          </button>
        </div>
      </div>
      <ErrorMessage error={check.error ?? baseline.error} />
      <CodeBlock label="감시 중인 쿼리" code={query.data.executableSql} />

      <section>
        <h2>전후 비교</h2>
        <Comparison data={data} />
      </section>

      {data.baseline && <Suggestions id={id} />}
    </>
  )
}

function Comparison({ data }) {
  const { baseline, current, check, missingIndexes } = data
  if (!baseline) return <p className="empty">기준 측정이 없습니다. 정상 상태에서 기준을 먼저 측정하세요.</p>
  return (
    <div className="card">
      {check?.reasons.length > 0 && (
        <ul className={`notice ${check.status === 'FAIL' ? 'critical' : 'warning'}`}>
          {check.reasons.map((reason) => <li key={reason}>{reason}</li>)}
          {missingIndexes.map((index) => (
            <li key={index.name}>기준 때 있던 인덱스가 사라졌습니다: <code>{index.name} ({index.columns.join(', ')})</code></li>
          ))}
        </ul>
      )}
      {current ? (
        <BeforeAfter
          before={baseline}
          after={current}
          beforeLabel="기준"
          afterLabel="현재"
          change={{ time: formatRatio(check.timeRatio), rows: formatRatio(check.rowsRatio) }}
        />
      ) : (
        <>
          <p>기준: {formatMs(baseline.execTimeMs)}, {formatCount(baseline.rowsExamined)}행 조회</p>
          <PlanTable plan={baseline.plan} caption="기준 실행 계획" />
          {!check && <p className="muted">아직 점검하지 않았습니다. &lsquo;다시 점검&rsquo;을 누르면 현재 상태와 비교합니다.</p>}
        </>
      )}
      <p className="muted">
        기준 측정 {formatTime(baseline.measuredAt)}{check && `, 점검 ${formatTime(check.checkedAt)}`}. {baseline.sampleCount}회 실행의 중앙값입니다.
      </p>
    </div>
  )
}

function Suggestions({ id }) {
  const suggestions = useQuery({
    queryKey: ['suggestions', id],
    queryFn: () => api.suggestions(id),
    refetchInterval: ({ state }) => (state.data?.some((each) => isInProgress(each.verification)) ? 1000 : false),
  })
  const generate = useAction(() => api.generateSuggestions(id))

  return (
    <section>
      <div className="row">
        <h2>수정안</h2>
        <button type="button" className="primary" onClick={() => generate.mutate()} disabled={generate.isPending}>
          {generate.isPending ? '분석 중' : suggestions.data?.length ? '다시 분석' : '수정안 만들기'}
        </button>
      </div>
      <ErrorMessage error={generate.error ?? suggestions.error} />
      {suggestions.isPending && <Loading />}
      {suggestions.data?.length === 0 && (
        <p className="empty">
          {generate.isSuccess
            ? '지금 실행 계획에서는 규칙으로 고칠 수 있는 문제를 찾지 못했습니다.'
            : 'EXPLAIN과 스키마를 분석해 바로 실행할 수 있는 DDL이나 쿼리를 만듭니다.'}
        </p>
      )}
      {suggestions.data?.map((each) => <SuggestionCard key={each.id} suggestion={each} />)}
    </section>
  )
}
