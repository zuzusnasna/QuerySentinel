import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { Link, useParams } from 'react-router'
import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { pollWhile } from '../api/polling.js'
import { useCanEdit } from '../api/useSession.js'
import { isInProgress } from '../api/verification.js'
import CodeBlock from '../components/CodeBlock.jsx'
import CopyButton from '../components/CopyButton.jsx'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import MuteControl from '../components/MuteControl.jsx'
import PlanComparison from '../components/PlanComparison.jsx'
import PlanTable from '../components/PlanTable.jsx'
import QuerySettings from '../components/QuerySettings.jsx'
import ResultTable from '../components/ResultTable.jsx'
import SuggestionCard from '../components/SuggestionCard.jsx'
import TrendChart from '../components/TrendChart.jsx'
import VariantTable from '../components/VariantTable.jsx'
import { formatRatio, formatTime } from '../format.js'
import { buildReport } from '../report.js'
import { STATES } from '../states.js'

export default function QueryDetailPage() {
  const { id } = useParams()
  const query = useQuery({ queryKey: ['query', id], queryFn: () => api.query(id) })
  const comparison = useQuery({ queryKey: ['comparison', id], queryFn: () => api.comparison(id) })
  const history = useQuery({ queryKey: ['history', id], queryFn: () => api.history(id) })
  const [refetchInterval] = useState(() => pollWhile((each) => each.some(({ verification }) => isInProgress(verification))))
  const suggestions = useQuery({
    queryKey: ['suggestions', id],
    queryFn: () => api.suggestions(id),
    refetchInterval,
  })
  const canEdit = useCanEdit()
  const check = useAction(() => api.check(id))
  const baseline = useAction(() => api.baseline(id))

  if (query.isPending || comparison.isPending) return <Loading />
  const loadError = query.error ?? comparison.error
  if (loadError) {
    return <ErrorMessage error={loadError} onRetry={() => { query.refetch(); comparison.refetch() }} />
  }

  const data = comparison.data
  const state = !data.baseline ? 'NO_BASELINE' : (data.check?.status ?? 'NOT_CHECKED')
  const verified = suggestions.data?.find(({ verification, superseded }) => !superseded && verification?.status === 'VERIFIED')?.verification
  const busy = check.isPending || baseline.isPending

  function measureBaseline() {
    if (!data.baseline || window.confirm('지금 상태를 새 기준으로 삼습니다. 느려진 상태라면 회귀가 정상으로 보이게 됩니다. 계속할까요?')) {
      baseline.mutate()
    }
  }

  return (
    <>
      <header className="page-head">
        <Link to="/">검사 결과표로 돌아가기</Link>
        <div className="row">
          <h1>{query.data.name}</h1>
          <div className="actions">
            {data.check && suggestions.data && (
              <CopyButton className="" label="리포트 복사" text={buildReport(query.data, data, suggestions.data)} />
            )}
            {canEdit && <button type="button" onClick={measureBaseline} disabled={busy}>
              {baseline.isPending ? '측정 중' : data.baseline ? '기준 다시 측정' : '기준 측정'}
            </button>}
            {canEdit && <button type="button" className="primary" onClick={() => check.mutate()} disabled={busy || !data.baseline}>
              {check.isPending ? '점검 중' : '다시 점검'}
            </button>}
          </div>
        </div>
      </header>
      <ErrorMessage error={check.error ?? baseline.error} />
      <Verdict id={id} data={data} state={state} verified={verified} />
      {data.baseline && <Suggestions id={id} suggestions={suggestions} />}
      <CodeBlock label="감시 중인 쿼리" code={data.sql} />
      <QuerySettings query={query.data} />
      <VariantTable variants={data.check?.variants} />
      <Plans data={data} />

      {data.baseline && history.data?.length > 0 && (
        <section>
          <h2>점검 추이</h2>
          <TrendChart history={history.data} baseline={data.baseline} />
        </section>
      )}
      <ErrorMessage error={history.error} />
    </>
  )
}

function Verdict({ id, data, state, verified }) {
  const { baseline, current, check, missingIndexes } = data
  const { tone, label } = STATES[state]
  if (!baseline) {
    return <p className="empty">기준 측정이 없습니다. 정상 상태에서 기준을 먼저 측정하세요.</p>
  }
  const columns = [
    { label: '기준', measurement: baseline },
    current && { label: '이번 결과', measurement: current, tone, changes: { rows: `기준의 ${formatRatio(check.rowsRatio)}`, time: `기준의 ${formatRatio(check.timeRatio)}` } },
    current && verified && { label: '수정안 적용', measurement: verified.after },
  ].filter(Boolean)
  return (
    <section aria-label="판정">
      <ResultTable caption="기준과 이번 결과" columns={columns} />
      <dl className="sheet">
        <div><dt>판정</dt><dd><strong className={tone}>{label}</strong></dd></div>
        <div>
          <dt>소견</dt>
          <dd>
            {!check && <p>&lsquo;다시 점검&rsquo;을 누르면 현재 상태와 비교합니다.</p>}
            {check?.reasons.length === 0 && <p>기준과 비교해 느려지지 않았습니다.</p>}
            {check?.reasons.map((reason) => <p key={reason}>{reason}</p>)}
            {missingIndexes.map((index) => (
              <p key={index.name}>기준 때 있던 인덱스가 사라졌습니다: <code>{index.name} ({index.columns.join(', ')})</code></p>
            ))}
          </dd>
        </div>
        {(data.mute || state === 'WARN' || state === 'FAIL') && <div><dt>알림</dt><dd><MuteControl id={id} mute={data.mute} /></dd></div>}
        <div>
          <dt>측정</dt>
          <dd>기준 {formatTime(baseline.measuredAt)}{check && `, 점검 ${formatTime(check.checkedAt)}`}. {baseline.sampleCount}회 실행의 중앙값입니다.{verified && ' 수정안은 샌드박스에서 잰 값입니다.'}</dd>
        </div>
      </dl>
    </section>
  )
}

function Plans({ data }) {
  if (!data.baseline) return null
  return (
    <section>
      <h2>{data.check?.planChanged ? '실행 계획이 바뀌었습니다' : '실행 계획'}</h2>
      {data.planChanges?.length > 0 && <ul className="points">{data.planChanges.map((change) => <li key={change}>{change}</li>)}</ul>}
      {data.current
        ? <PlanComparison before={data.baseline} after={data.current} beforeLabel="기준" afterLabel="현재" />
        : <PlanTable plan={data.baseline.plan} caption="기준 실행 계획" />}
    </section>
  )
}

function Suggestions({ id, suggestions }) {
  const canEdit = useCanEdit()
  const generate = useAction(() => api.generateSuggestions(id))
  return (
    <section>
      <div className="row">
        <h2>수정안</h2>
        {canEdit && <button type="button" className={suggestions.data?.length ? undefined : 'primary'} onClick={() => generate.mutate()} disabled={generate.isPending}>
          {generate.isPending ? '분석 중' : suggestions.data?.length ? '다시 분석' : '수정안 만들기'}
        </button>}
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
