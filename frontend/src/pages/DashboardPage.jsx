import { useQuery } from '@tanstack/react-query'
import { Link, useSearchParams } from 'react-router'
import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { useNoDatabase } from '../api/useHealth.js'
import { useCanEdit } from '../api/useSession.js'
import CheckStrip from '../components/CheckStrip.jsx'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import NextActions from '../components/NextActions.jsx'
import Owl from '../components/Owl.jsx'
import WorstQuery from '../components/WorstQuery.jsx'
import StatusTimeline from '../components/StatusTimeline.jsx'
import { formatCount, formatImprovement, formatMs, formatRatio, formatTime } from '../format.js'
import { STATES } from '../states.js'
import { TableHeader, TableBody, TableRow, TableHeaderCell, TableCell, Table } from '@astryxdesign/core/Table'
import { EmptyState } from '@astryxdesign/core/EmptyState'
import { TextInput } from '@astryxdesign/core/TextInput'
import { ToggleButton, ToggleButtonGroup } from '@astryxdesign/core/ToggleButton'
import Button from '../components/Button.jsx'

const SEVERITY = ['FAIL', 'WARN', 'NOT_CHECKED', 'NO_BASELINE', 'OK']

const FILTERS = [
  { key: 'all', label: '전체', states: SEVERITY },
  { key: 'fail', label: '실패', states: ['FAIL'] },
  { key: 'warn', label: '경고', states: ['WARN'] },
  { key: 'ok', label: '정상', states: ['OK'] },
  { key: 'idle', label: '점검 안 됨', states: ['NOT_CHECKED', 'NO_BASELINE'] },
]

export default function DashboardPage() {
  const summary = useQuery({ queryKey: ['summary'], queryFn: api.summary })
  if (summary.isPending) return <Loading />
  if (summary.isError) return <ErrorMessage error={summary.error} onRetry={summary.refetch} />
  if (summary.data.queries.length === 0) return <Empty />
  const slow = slowest(summary.data.queries)
  return (
    <>
      <Overview summary={summary.data} />
      <div className={slow.length ? 'dash two' : 'dash'}>
        <div className="pane">
          <QueryTable queries={summary.data.queries} />
          <NextActions slow={slow} />
          <StatusTimeline queries={summary.data.queries} />
          <Fixes fixes={summary.data.fixes ?? []} />
        </div>
        {slow.length > 0 && <WorstQuery key={slow[0].id} id={slow[0].id} name={slow[0].name} />}
      </div>
    </>
  )
}

function Overview({ summary }) {
  const { warn, fail, unchecked, queries } = summary
  const checkAll = useAction(api.checkAll)
  const canEdit = useCanEdit()
  const noDatabase = useNoDatabase()
  const checkedAt = queries.map((query) => query.checkedAt).filter(Boolean).toSorted().at(-1)

  const attention = fail + warn
  const slow = slowest(queries)
  return (
    <header className="hero">
      <Owl kind={noDatabase ? 'idle' : fail ? 'fail' : warn ? 'warn' : unchecked === queries.length ? 'idle' : 'ok'} size={112} />
      <div className="say">
        <p className="prompt" aria-hidden="true">querysentinel $ check --all</p>
        <h1>{noDatabase ? 'DB가 연결되지 않아 점검할 수 없습니다' : attention ? `쿼리 ${queries.length}개 중 ${attention}개가 느려졌습니다` : unchecked === queries.length ? '점검을 시작하세요' : '느려진 쿼리가 없습니다'}</h1>
        {noDatabase && <p>아래 수치는 DB 연결이 없어지기 전의 결과입니다. 지금 상태가 아닙니다.</p>}
        <p className="muted">{checkedAt ? `마지막 점검 ${formatTime(checkedAt)}` : '점검 전'}. 실패 {fail}, 경고 {warn}, 정상 {summary.ok}</p>
        {!noDatabase && <dl className={`bubble ${fail ? 'fail' : warn ? 'warn' : ''}`}><dt className="visually-hidden">요약</dt><dd><Opinion summary={summary} /></dd></dl>}
        <div className="row start">
          {slow.length > 0 && <Button variant="primary" label="원인과 수정안" href={`/queries/${slow[0].id}`} />}
          {canEdit && <Button variant={slow.length ? 'secondary' : 'primary'} label={checkAll.isPending ? '점검 중' : '전체 다시 점검'} onClick={() => checkAll.mutate()}
            disabled={noDatabase || checkAll.isPending || queries.every((query) => query.state === 'NO_BASELINE')} />}
        </div>
        <ErrorMessage error={checkAll.error} />
      </div>
    </header>
  )
}

/** 사용자가 적용하고 다시 잰 수정안. 고친 효과를 확인할 수 있게 한다. */
function Fixes({ fixes }) {
  if (fixes.length === 0) return null
  return (
    <section>
      <h2>수정 전후 실행 시간</h2>
      <ul className="fixes">
        {fixes.map((fix) => (
          <li key={`${fix.queryId} ${fix.appliedAt}`}>
            <Link className="name" to={`/queries/${fix.queryId}`}>{fix.name}</Link>
            <span className="figure">{formatMs(fix.beforeMs)} → {formatMs(fix.afterMs)}</span>
            <span className="muted">{formatImprovement((1 - fix.afterMs / fix.beforeMs) * 100)}, {formatTime(fix.appliedAt)}</span>
          </li>
        ))}
      </ul>
    </section>
  )
}

const bySeverity = (queries) => queries.toSorted((a, b) => SEVERITY.indexOf(a.state) - SEVERITY.indexOf(b.state))

/** 실패, 경고 순으로, 같으면 더 느려진 것부터 */
function slowest(queries) {
  return queries
    .filter((query) => query.state === 'FAIL' || query.state === 'WARN')
    .toSorted((a, b) => SEVERITY.indexOf(a.state) - SEVERITY.indexOf(b.state) || (b.timeRatio ?? Infinity) - (a.timeRatio ?? Infinity))
}

function Opinion({ summary: { ok, warn, fail, unchecked, queries } }) {
  const worst = slowest(queries)[0]
  if (!worst) {
    return unchecked
      ? `쿼리 ${unchecked}개를 아직 점검하지 않았습니다. 점검하면 기준 측정과 비교해 느려진 쿼리를 찾습니다.`
      : `쿼리 ${ok}개가 모두 정상입니다. 기준 측정과 비교해 느려진 쿼리가 없습니다.`
  }
  const others = fail + warn - 1
  return (
    <>
      <strong className={STATES[worst.state].tone}>{worst.name}</strong>에 {worst.state === 'FAIL' ? '조치가 필요합니다' : '주의가 필요합니다'}. {worst.reasons[0]}
      {others > 0 && ` 확인할 쿼리가 ${others}개 더 있습니다.`}
      {others === 0 && ok > 0 && ` 나머지 ${unchecked ? '가운데 ' : ''}${ok}개는 정상입니다.`}
    </>
  )
}

function QueryTable({ queries }) {
  // 걸러 본 상태를 주소에 남겨, 새로 고치거나 링크를 공유해도 그대로 보이게 한다
  const [params, setParams] = useSearchParams()
  const filter = FILTERS.find((each) => each.key === params.get('state')) ?? FILTERS[0]
  const search = params.get('q') ?? ''

  function update(key, value) {
    setParams((previous) => {
      if (value) previous.set(key, value)
      else previous.delete(key)
      return previous
    }, { replace: true })
  }

  const shown = bySeverity(queries)
    .filter((query) => filter.states.includes(query.state) && query.name.toLowerCase().includes(search.trim().toLowerCase()))

  return (
    <section>
      <div className="row">
        <h2>감시 중인 쿼리</h2>
        <div className="row">
          <ToggleButtonGroup label="상태로 거르기" value={filter.key} onChange={(key) => key && update('state', key === 'all' ? '' : key)}>
            {FILTERS.map(({ key, label, states }) => (
              <ToggleButton key={key} value={key} label={`${label} ${queries.filter((query) => states.includes(query.state)).length}`} />
            ))}
          </ToggleButtonGroup>
          <TextInput type="search" label="쿼리 이름 검색" isLabelHidden width={200} placeholder="이름 검색" value={search}
            onChange={(value) => update('q', value)} />
        </div>
      </div>
      {shown.length === 0 ? <EmptyState title="조건에 맞는 쿼리가 없습니다." isCompact /> : (
        <Table className="stack">
            <TableHeader>
              <TableRow>
                <TableHeaderCell scope="col">쿼리</TableHeaderCell>
                <TableHeaderCell scope="col">상태</TableHeaderCell>
                <TableHeaderCell scope="col">최근 점검 30회</TableHeaderCell>
                <TableHeaderCell scope="col" className="number">실행 시간</TableHeaderCell>
                <TableHeaderCell scope="col" className="number">조회 행</TableHeaderCell>
              </TableRow>
            </TableHeader>
            <TableBody>
              {shown.map((query) => <QueryRow key={query.id} query={query} />)}
            </TableBody>
          </Table>
      )}
      <p className="muted">칸이 높을수록 기준보다 느린 점검입니다. 점선이 기준이고 오른쪽이 최근입니다. 기준의 몇 배인지로 판정하고, 시간 기준을 따로 정한 쿼리는 그 값으로 판정합니다. 실행 계획과 조회 행 수가 그대로이고 시간만 측정 오차 안에서 늘었으면 정상으로 봅니다.</p>
    </section>
  )
}

function QueryRow({ query }) {
  const { id, name, state, reasons, timeRatio, rowsRatio, baselineMs, history, checkedAt, owner, mute } = query
  // 기준을 다시 잰 뒤에는 옛 기준으로 점검한 값을 결과로 보이지 않는다
  const latest = checkedAt ? history.at(-1) : null
  const { tone } = STATES[state]
  const mark = (ratio) => (ratio >= 1.5 ? tone : undefined)
  return (
    <TableRow>
      <TableHeaderCell scope="row">
        <Link className="name" to={`/queries/${id}`}>{name}</Link>
        {reasons.map((reason) => <p key={reason} className="muted">{reason}</p>)}
        {owner && <p className="muted">담당 {owner}</p>}
        {mute && <p className="muted">{formatTime(mute.until)}까지 알림 끔</p>}
      </TableHeaderCell>
      <TableCell data-label="상태"><span className="state"><Owl kind={tone} /><span className={tone}>{STATES[state].label}</span></span></TableCell>
      <TableCell data-label="최근 점검"><CheckStrip history={history} baselineMs={baselineMs} /></TableCell>
      <TableCell data-label="실행 시간" className="number">
        <span className={mark(timeRatio)}>{formatMs(latest?.execTimeMs)}</span>
        {baselineMs != null && <p className="muted">기준 {formatMs(baselineMs)}{timeRatio != null && <>, <span className={mark(timeRatio)}>{formatRatio(timeRatio)}</span></>}</p>}
      </TableCell>
      <TableCell data-label="조회 행" className="number">
        <span className={mark(rowsRatio)}>{rowsRatio == null ? '-' : formatCount(latest?.rowsExamined)}</span>
        {rowsRatio != null && <p className="muted">기준의 <span className={mark(rowsRatio)}>{formatRatio(rowsRatio)}</span></p>}
      </TableCell>
    </TableRow>
  )
}

function Empty() {
  return (
    <section className="overview">
      <div className="verdict">
        <Owl kind="idle" size={112} />
        <h1>느린 조회와 빠진 인덱스를 찾습니다</h1>
        <p>프로젝트 파일을 올리거나 DB를 연결하면 문제와 수정 방법을 보여줍니다. 중요한 쿼리를 등록해 두면 느려졌을 때 알려줍니다.</p>
        <div className="row start">
          <Button variant="primary" label="진단 시작하기" href="/diagnose" />
        </div>
      </div>
      <div className="guide">
        <h2>감시할 쿼리를 등록하세요</h2>
        <p>정상 상태에서 측정한 값을 기준으로 저장해 두고, 느려진 쿼리와 수정 방법을 찾습니다.</p>
        <Button label="쿼리 등록하기" href="/queries" />
      </div>
    </section>
  )
}
