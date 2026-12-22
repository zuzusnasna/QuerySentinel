import { useQuery } from '@tanstack/react-query'
import { Link, useSearchParams } from 'react-router'
import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { useCanEdit } from '../api/useSession.js'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import Sparkline from '../components/Sparkline.jsx'
import StateBadge from '../components/StateBadge.jsx'
import { formatCount, formatMs, formatRatio, formatTime } from '../format.js'
import { STATES } from '../states.js'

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
  return (
    <>
      <Overview summary={summary.data} />
      <QueryTable queries={summary.data.queries} />
    </>
  )
}

function Overview({ summary }) {
  const { ok, warn, fail, unchecked, queries } = summary
  const checkAll = useAction(api.checkAll)
  const canEdit = useCanEdit()
  const checkedAt = queries.map((query) => query.checkedAt).filter(Boolean).toSorted().at(-1)

  return (
    <section>
      <div className="row">
        <h1>쿼리 검사 결과표</h1>
        {canEdit && <button type="button" className="primary" onClick={() => checkAll.mutate()}
          disabled={checkAll.isPending || queries.every((query) => query.state === 'NO_BASELINE')}>
          {checkAll.isPending ? '점검 중' : '전체 다시 점검'}
        </button>}
      </div>
      <ErrorMessage error={checkAll.error} />
      <div>
        <dl className="sheet columns">
          <div><dt>검사 일시</dt><dd>{checkedAt ? formatTime(checkedAt) : '점검 전'}</dd></div>
          <div><dt>검사 항목</dt><dd>쿼리 {queries.length}개</dd></div>
          <div><dt>판정</dt><dd>실패 {fail}, 경고 {warn}, 정상 {ok}{unchecked > 0 && `, 점검 안 됨 ${unchecked}`}</dd></div>
        </dl>
        <dl className="sheet">
          <div><dt>종합 소견</dt><dd className="opinion"><Opinion summary={summary} /></dd></div>
        </dl>
      </div>
    </section>
  )
}

function Opinion({ summary: { ok, warn, fail, unchecked, queries } }) {
  const worst = queries
    .filter((query) => query.state === 'FAIL' || query.state === 'WARN')
    .toSorted((a, b) => SEVERITY.indexOf(a.state) - SEVERITY.indexOf(b.state) || (b.timeRatio ?? Infinity) - (a.timeRatio ?? Infinity))[0]
  if (!worst) {
    return unchecked
      ? `쿼리 ${unchecked}개를 아직 점검하지 않았습니다. 점검하면 기준 측정과 비교해 느려진 쿼리를 찾습니다.`
      : `쿼리 ${ok}개가 모두 정상입니다. 기준 측정과 비교해 느려진 쿼리가 없습니다.`
  }
  const others = fail + warn - 1
  return (
    <>
      <strong className={STATES[worst.state].tone}>{worst.name}</strong>에 {worst.state === 'FAIL' ? '조치가 필요합니다' : '주의가 필요합니다'}. {worst.reasons[0]}
      {others > 0 && ` 이 밖에도 ${others}개를 살펴봐야 합니다.`}
      {others === 0 && ok > 0 && ` 나머지 ${unchecked ? '가운데 ' : ''}${ok}개는 정상입니다.`}
      {' '}<Link to={`/queries/${worst.id}`}>원인과 수정안 보기</Link>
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

  const shown = queries
    .filter((query) => filter.states.includes(query.state) && query.name.toLowerCase().includes(search.trim().toLowerCase()))
    .toSorted((a, b) => SEVERITY.indexOf(a.state) - SEVERITY.indexOf(b.state))

  return (
    <section>
      <div className="row">
        <h2>감시 중인 쿼리</h2>
        <div className="row">
          <div className="segmented" role="group" aria-label="상태로 거르기">
            {FILTERS.map(({ key, label, states }) => (
              <button key={key} type="button" aria-pressed={filter.key === key} onClick={() => update('state', key === 'all' ? '' : key)}>
                {label} {queries.filter((query) => states.includes(query.state)).length}
              </button>
            ))}
          </div>
          <input type="search" id="query-search" aria-label="쿼리 이름 검색" placeholder="이름 검색" value={search}
            onChange={(event) => update('q', event.target.value)} />
        </div>
      </div>
      {shown.length === 0 ? <p className="empty">조건에 맞는 쿼리가 없습니다.</p> : (
        <div className="table-scroll">
          <table className="stack">
            <thead>
              <tr>
                <th scope="col" rowSpan={2}>검사 항목</th>
                <th scope="colgroup" colSpan={2}>조회 행</th>
                <th scope="colgroup" colSpan={3}>시간</th>
                <th scope="col" rowSpan={2}>시간 추이</th>
                <th scope="col" rowSpan={2}>점검 시각</th>
                <th scope="col" rowSpan={2}>판정</th>
              </tr>
              <tr>
                <th scope="col" className="number">결과</th>
                <th scope="col" className="number">기준 대비</th>
                <th scope="col" className="number">기준</th>
                <th scope="col" className="number">결과</th>
                <th scope="col" className="number">기준 대비</th>
              </tr>
            </thead>
            <tbody>
              {shown.map((query) => <QueryRow key={query.id} query={query} />)}
            </tbody>
          </table>
        </div>
      )}
      <p className="muted">기준의 몇 배인지로 판정하고, 시간 기준을 따로 정한 쿼리는 그 값으로 판정합니다. 실행 계획과 조회 행 수가 그대로이고 시간만 측정 오차 안에서 늘었으면 정상으로 봅니다.</p>
    </section>
  )
}

function QueryRow({ query }) {
  const { id, name, state, reasons, timeRatio, rowsRatio, baselineMs, history, checkedAt, owner, mute } = query
  // 기준을 다시 잰 뒤에는 옛 기준으로 점검한 값을 결과로 보이지 않는다
  const latest = checkedAt ? history.at(-1) : null
  const { tone } = STATES[state]
  const mark = (ratio) => `number ${ratio >= 1.5 ? tone : ''}`
  return (
    <tr>
      <th scope="row">
        <Link className={`name ${tone}`} to={`/queries/${id}`}>{name}</Link>
        {reasons.map((reason) => <p key={reason} className="muted">{reason}</p>)}
        {owner && <p className="muted">담당 {owner}</p>}
        {mute && <p className="muted">{formatTime(mute.until)}까지 알림 끔</p>}
      </th>
      <td data-label="조회 행" className={mark(rowsRatio)}>{rowsRatio == null ? '-' : formatCount(latest?.rowsExamined)}</td>
      <td data-label="행 수 배율" className={mark(rowsRatio)}>{formatRatio(rowsRatio)}</td>
      <td data-label="기준 시간" className="number">{formatMs(baselineMs)}</td>
      <td data-label="시간" className={mark(timeRatio)}>{formatMs(latest?.execTimeMs)}</td>
      <td data-label="시간 배율" className={mark(timeRatio)}>{formatRatio(timeRatio)}</td>
      <td data-label="시간 추이"><Sparkline history={history} /></td>
      <td data-label="점검 시각" className="time">{formatTime(checkedAt)}</td>
      <td data-label="판정" className="nowrap"><StateBadge state={state} /></td>
    </tr>
  )
}

function Empty() {
  return (
    <div className="split">
      <section className="guide">
        <h1>감시할 쿼리를 등록하세요</h1>
        <p>정상일 때를 기준으로 재 두면, 변경 뒤에 느려진 쿼리와 고치는 방법을 찾아 줍니다.</p>
        <Link className="button primary" to="/queries">쿼리 등록하기</Link>
      </section>
      <section className="guide">
        <h2>샘플로 먼저 보기</h2>
        <p>프로젝트 루트에서 실행하면 샘플 쿼리 11개가 등록됩니다.</p>
        <pre>node --env-file=.env sample-app/register-queries.mjs</pre>
      </section>
    </div>
  )
}
