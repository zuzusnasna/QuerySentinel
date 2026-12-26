import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { useSearchParams } from 'react-router'
import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { pollWhile } from '../api/polling.js'
import { useNoDatabase } from '../api/useHealth.js'
import { useCanEdit } from '../api/useSession.js'
import { isInProgress } from '../api/verification.js'
import CodeBlock from '../components/CodeBlock.jsx'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import ImpactTable from '../components/ImpactTable.jsx'
import StorageCost from '../components/StorageCost.jsx'
import { formatTime } from '../format.js'
import { ProgressBar } from '@astryxdesign/core/ProgressBar'
import { EmptyState } from '@astryxdesign/core/EmptyState'
import { TextInput } from '@astryxdesign/core/TextInput'
import { TextArea } from '@astryxdesign/core/TextArea'
import { Banner } from '@astryxdesign/core/Banner'
import { ToggleButton, ToggleButtonGroup } from '@astryxdesign/core/ToggleButton'
import Button from '../components/Button.jsx'

const KINDS = { DDL: '스키마 변경', GROWTH: '데이터 증가' }

export default function SimulatePage() {
  // 고른 시험을 주소에 남겨, 새로 고치거나 링크를 공유해도 그대로 보이게 한다
  const [params, setParams] = useSearchParams()
  const kind = params.get('kind') === 'GROWTH' ? 'GROWTH' : 'DDL'
  const [refetchInterval] = useState(() => pollWhile((experiments) => experiments.some(isInProgress)))
  const recent = useQuery({
    queryKey: ['experiments', kind],
    queryFn: () => api.experiments(kind),
    refetchInterval,
  })
  const canEdit = useCanEdit()
  const noDatabase = useNoDatabase()
  const running = recent.data?.some(isInProgress) ?? false

  return (
    <>
      <header className="page-head">
        <h1>미리 시험하기</h1>
        <p className="prose">테이블을 복제한 임시 스키마에서 감시 쿼리가 얼마나 달라지는지 측정합니다. 대상 DB는 바뀌지 않습니다.</p>
        <ToggleButtonGroup label="시험 종류" value={kind} onChange={(key) => { if (key) setParams({ kind: key }) }}>
          {Object.entries(KINDS).map(([key, label]) => <ToggleButton key={key} value={key} label={label} />)}
        </ToggleButtonGroup>
      </header>
      {!canEdit ? <p className="muted">보기 권한이라 지난 시험 결과만 볼 수 있습니다.</p>
        : noDatabase ? <p className="muted">DB를 연결하면 시험할 수 있습니다.</p> : kind === 'DDL'
        ? <DdlForm key={params.get('ddl')} initial={params.get('ddl') ?? ''} running={running} />
        : <GrowthForm running={running} />}
      <section>
        <h2>최근 시험</h2>
        {recent.isPending && <Loading />}
        <ErrorMessage error={recent.error} onRetry={recent.refetch} />
        {recent.data?.length === 0 && <EmptyState title="아직 시험한 기록이 없습니다." isCompact />}
        {recent.data?.map((experiment, index) => <Experiment key={experiment.id} experiment={experiment} open={index === 0} />)}
      </section>
    </>
  )
}

function DdlForm({ initial, running }) {
  const [ddl, setDdl] = useState(initial)
  const start = useAction(api.tryDdl)
  const busy = running || start.isPending

  function submit(event) {
    event.preventDefault()
    start.mutate(ddl)
  }

  return (
    <form className="form" onSubmit={submit}>
      <TextArea label="시험할 DDL" htmlName="ddl" value={ddl} onChange={setDdl} rows={3} htmlMaxLength={2000} spellCheck={false} required
        placeholder="ALTER TABLE orders DROP INDEX idx_orders_user_created" />
      <p className="muted">인덱스 추가·삭제·이름 변경·숨김, 컬럼 추가·변경·삭제를 시험할 수 있습니다. 같은 테이블의 문장은 3개까지 ;로 이어 한 번에 시험합니다.</p>
      <div className="row start">
        <Button type="submit" variant="primary" disabled={busy} label={busy ? '시험 중' : '영향 시험하기'} />
      </div>
      <ErrorMessage error={start.error} />
    </form>
  )
}

function GrowthForm({ running }) {
  const [factor, setFactor] = useState('5')
  const start = useAction(api.tryGrowth)
  const busy = running || start.isPending

  function submit(event) {
    event.preventDefault()
    start.mutate(Number(factor))
  }

  return (
    <form className="form" onSubmit={submit}>
      <TextInput label="데이터를 몇 배로 늘릴까요? (2~10)" type="number" htmlName="factor" min={2} max={10} step={1} value={factor} onChange={setFactor} required />
      <p className="muted">기존 행의 값을 반복해 늘립니다. 회원 수처럼 값의 종류가 함께 늘어나는 서비스라면 실제보다 느리게 나올 수 있습니다.</p>
      <div className="row start">
        <Button type="submit" variant="primary" disabled={busy} label={busy ? '시험 중' : '늘려서 측정하기'} />
      </div>
      <ErrorMessage error={start.error} />
    </form>
  )
}

function Experiment({ experiment, open }) {
  const { kind, ddl, factor, status, impacts, notes, message } = experiment
  const title = kind === 'DDL' ? ddl : `데이터 ${factor}배`
  if (isInProgress(experiment)) {
    return (
      <div role="status">
        <p><strong>{title}</strong></p>
        <p className="muted">테이블을 복제해 변경 전후를 측정하고 있습니다. 데이터가 크면 몇 분 걸릴 수 있습니다.</p>
        <ProgressBar className="progress" label="진행 중" isLabelHidden isIndeterminate />
      </div>
    )
  }
  return (
    <details className="experiment" open={open}>
      <summary><strong>{title}</strong> <span className="muted">{formatTime(experiment.finishedAt)} · {summarize(experiment)}</span></summary>
      <div className="verification">
        {message && <Banner status={status === 'SKIPPED' ? 'warning' : 'error'} title={message} />}
        {ddl && <CodeBlock label="시험한 DDL" code={`${ddl};`} />}
        <StorageCost {...experiment} />
        {impacts?.length > 0 && <ImpactTable impacts={impacts} caption={kind === 'DDL' ? '이 테이블을 쓰는 감시 쿼리' : `데이터가 ${factor}배일 때`} />}
        {notes.map((note) => <p key={note} className="muted">{note}</p>)}
        {status === 'DONE' && kind === 'GROWTH' && <p className="muted">늘린 뒤 100ms를 넘으면 경고, 1초를 넘으면 실패입니다. 원래와 1.5배 이상 차이 날 때만 적용합니다.</p>}
      </div>
    </details>
  )
}

function summarize({ status, impacts }) {
  if (status === 'FAILED') return '시험하지 못함'
  if (status === 'SKIPPED') return '건너뜀'
  const worse = impacts.filter((impact) => impact.status !== 'OK').length
  return worse ? `${impacts.length}개 가운데 ${worse}개가 느려짐` : `${impacts.length}개 모두 문제없음`
}
