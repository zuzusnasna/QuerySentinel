import { useQuery, useQueryClient } from '@tanstack/react-query'
import { useEffect, useState } from 'react'
import { useParams } from 'react-router'
import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { pollWhile } from '../api/polling.js'
import { useNoDatabase } from '../api/useHealth.js'
import { useCanEdit } from '../api/useSession.js'
import { isInProgress } from '../api/verification.js'
import CodeBlock from '../components/CodeBlock.jsx'
import CopyButton from '../components/CopyButton.jsx'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import LlmSwitch from '../components/LlmSwitch.jsx'
import MuteControl from '../components/MuteControl.jsx'
import PlanComparison from '../components/PlanComparison.jsx'
import PlanTable from '../components/PlanTable.jsx'
import QueryHero from '../components/QueryHero.jsx'
import QuerySettings from '../components/QuerySettings.jsx'
import RowField from '../components/RowField.jsx'
import SuggestionCard from '../components/SuggestionCard.jsx'
import TrendChart from '../components/TrendChart.jsx'
import VariantTable from '../components/VariantTable.jsx'
import { formatCount, formatTime } from '../format.js'
import { buildReport } from '../report.js'
import { ProgressBar } from '@astryxdesign/core/ProgressBar'
import { EmptyState } from '@astryxdesign/core/EmptyState'
import { Banner } from '@astryxdesign/core/Banner'
import Button from '../components/Button.jsx'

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
  const noDatabase = useNoDatabase()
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
    if (!data.baseline || window.confirm('지금 상태를 새 기준으로 저장합니다. 이미 느려진 상태라면 앞으로 정상으로 판정됩니다. 계속할까요?')) {
      baseline.mutate()
    }
  }

  return (
    <>
      <QueryHero name={query.data.name} state={state} data={data} suggestions={suggestions.data ?? []}>
        <div className="actions">
          {canEdit && <Button variant="primary" onClick={() => check.mutate()} disabled={noDatabase || busy || !data.baseline} label={check.isPending ? '점검 중' : '다시 점검'} />}
          {canEdit && <Button onClick={measureBaseline} disabled={noDatabase || busy} label={baseline.isPending ? '측정 중' : data.baseline ? '기준 다시 측정' : '기준 측정'} />}
          {data.check && suggestions.data && (
            <CopyButton variant="secondary" label="리포트 복사" text={buildReport(query.data, data, suggestions.data)} />
          )}
        </div>
        <ErrorMessage error={check.error ?? baseline.error} />
        {!data.baseline && <EmptyState title="기준 측정이 없습니다. 정상 상태에서 기준을 먼저 측정하세요." isCompact />}
      </QueryHero>
      <div className="flow">
        <div className="flow-main">
          <Cause data={data} />
          {data.baseline && <Suggestions id={id} suggestions={suggestions} />}
          {data.baseline && history.data?.length > 0 && (
            <section>
              <h2>점검 추이</h2>
              <TrendChart history={history.data} baseline={data.baseline} thresholds={query.data} />
            </section>
          )}
          <ErrorMessage error={history.error} />
          <VariantTable variants={data.check?.variants} />
        </div>
        <aside className="flow-side">
          {data.baseline && (
            <section>
              <h2>측정</h2>
              <dl className="facts">
                <div><dt>기준</dt><dd>{formatTime(data.baseline.measuredAt)}</dd></div>
                {data.check && <div><dt>점검</dt><dd>{formatTime(data.check.checkedAt)}</dd></div>}
              </dl>
              <p className="muted">{data.baseline.sampleCount}회 실행의 중앙값입니다.</p>
            </section>
          )}
          {data.baseline && (data.mute || state === 'WARN' || state === 'FAIL') && <section><h2>알림</h2><MuteControl id={id} mute={data.mute} /></section>}
          <QuerySettings query={query.data} />
        </aside>
      </div>
    </>
  )
}

function Cause({ data }) {
  const { check, current } = data
  const slow = check && check.status !== 'OK'
  return (
    <section>
      <h2>{slow ? '느려진 과정' : '감시 중인 쿼리'}</h2>
      <CodeBlock label="실행한 쿼리" code={data.sql} />
      {slow && current?.rowsExamined > 0 && current.rowsReturned != null && !current.rowsPartial && (
        <figure className="reading">
          <figcaption><strong>{formatCount(current.rowsExamined)}행</strong>을 읽고 <strong>{formatCount(current.rowsReturned)}행</strong>을 돌려줍니다 <span className="muted">이번 점검 실측</span></figcaption>
          <RowField read={current.rowsExamined} returned={current.rowsReturned} />
        </figure>
      )}
      <Plans data={data} />
    </section>
  )
}

function Plans({ data }) {
  if (!data.baseline) return null
  return (
    <section>
      <h3>{data.check?.planChanged ? '실행 계획이 바뀌었습니다' : '실행 계획'}</h3>
      {data.planChanges?.length > 0 && <ul className="points">{data.planChanges.map((change) => <li key={change}>{change}</li>)}</ul>}
      {data.current
        ? <PlanComparison before={data.baseline} after={data.current} beforeLabel="기준" afterLabel="현재" />
        : <PlanTable plan={data.baseline.plan} caption="기준 실행 계획" />}
    </section>
  )
}

/** 로컬 LLM에 물은 상태. 답이 오면 수정안 목록을 다시 읽는다. 규칙의 수정안이 검증에서 떨어지면 서버가 LLM에 묻기 시작한다. */
function useLlm(id, verifying) {
  const queryClient = useQueryClient()
  const [refetchInterval] = useState(() => pollWhile(isInProgress))
  const llm = useQuery({ queryKey: ['llm', id], queryFn: () => api.llm(id), refetchInterval })
  const asking = isInProgress(llm.data)
  useEffect(() => {
    if (!asking) return undefined
    return () => queryClient.invalidateQueries({ queryKey: ['suggestions', id] })
  }, [queryClient, id, asking])
  useEffect(() => {
    if (!verifying) return undefined
    return () => queryClient.invalidateQueries({ queryKey: ['llm', id] })
  }, [queryClient, id, verifying])
  return llm
}

function Suggestions({ id, suggestions }) {
  const canEdit = useCanEdit()
  const generate = useAction(() => api.generateSuggestions(id))
  const llm = useLlm(id, suggestions.data?.some((each) => isInProgress(each.verification)) ?? false)
  const asking = isInProgress(llm.data)
  return (
    <section id="fixes">
      <div className="row">
        <h2>수정안</h2>
        {canEdit && <Button variant={suggestions.data?.length ? 'secondary' : 'primary'} onClick={() => generate.mutate()} disabled={generate.isPending}
          label={generate.isPending ? '분석 중' : suggestions.data?.length ? '다시 분석' : '수정안 만들기'} />}
      </div>
      <LlmSwitch />
      <ErrorMessage error={generate.error ?? suggestions.error ?? llm.error} />
      <div role="status">
        {asking && <p className="muted">규칙으로 고치지 못해 로컬 LLM에 묻고 있습니다. 받은 답은 샌드박스에서 측정하고, 효과가 없으면 최대 3번까지 묻습니다. 몇 분 걸릴 수 있습니다.</p>}
        {llm.data?.status === 'NO_FIX' && <p className="muted">{llm.data.message}</p>}
        {llm.data?.status === 'FAILED' && <Banner status="error" title={`로컬 LLM에서 수정안을 받지 못했습니다: ${llm.data.message ?? ''}`} />}
      </div>
      {asking && <ProgressBar className="progress" label="진행 중" isLabelHidden isIndeterminate />}
      {suggestions.isPending && <Loading />}
      {suggestions.data?.length === 0 && !asking && (
        <EmptyState isCompact title={generate.isSuccess
          ? '지금 실행 계획에서는 규칙으로 고칠 수 있는 문제를 찾지 못했습니다.'
          : 'EXPLAIN과 스키마를 분석해 바로 실행할 수 있는 DDL이나 쿼리를 만듭니다.'} />
      )}
      {suggestions.data?.map((each) => <SuggestionCard key={each.id} suggestion={each} />)}
    </section>
  )
}
