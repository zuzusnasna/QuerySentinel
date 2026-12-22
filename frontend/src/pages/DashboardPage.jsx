import { useQuery } from '@tanstack/react-query'
import { Link, useSearchParams } from 'react-router'
import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { useCanEdit } from '../api/useSession.js'
import Bars from '../components/Bars.jsx'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import Sparkline from '../components/Sparkline.jsx'
import StateBadge from '../components/StateBadge.jsx'
import { formatMs, formatRatio, formatTime } from '../format.js'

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
      <Hero summary={summary.data} />
      <QueryTable queries={summary.data.queries} />
    </>
  )
}

function Hero({ summary }) {
  const { ok, warn, fail, unchecked, queries } = summary
  const checkAll = useAction(api.checkAll)
  const canEdit = useCanEdit()
  const worst = queries
    .filter((query) => query.state === 'FAIL' || query.state === 'WARN')
    .toSorted((a, b) => SEVERITY.indexOf(a.state) - SEVERITY.indexOf(b.state) || (b.timeRatio ?? Infinity) - (a.timeRatio ?? Infinity))[0]
  const tone = fail ? 'fail' : warn ? 'warn' : unchecked ? 'idle' : 'ok'
  const title = fail ? `쿼리 ${fail}개가 느려졌습니다`
    : warn ? `쿼리 ${warn}개를 살펴봐야 합니다`
      : unchecked ? `쿼리 ${unchecked}개를 아직 점검하지 않았습니다`
        : `쿼리 ${ok}개가 모두 정상입니다`
  const currentMs = worst?.history.at(-1)?.execTimeMs

  return (
    <section className="hero">
      <div className={`block hero-main ${tone}`}>
        <h1>{title}</h1>
        {worst ? (
          <>
            <p className="hero-name">{worst.name}</p>
            {currentMs != null && (
              <Bars title="실행 시간" change={formatRatio(worst.timeRatio)} format={formatMs}
                items={[{ label: '기준', value: worst.baselineMs }, { label: '현재', value: currentMs }]} />
            )}
            <p>{worst.reasons[0]}</p>
            <Link className="button primary" to={`/queries/${worst.id}`}>원인과 수정안 보기</Link>
          </>
        ) : (
          <p>{unchecked ? '점검하면 기준 측정과 비교해 느려진 쿼리를 찾습니다.' : '기준 측정과 비교해 느려진 쿼리가 없습니다.'}</p>
        )}
      </div>
      <div className="hero-side">
        <div className={`block ${tone === 'ok' ? 'plain' : 'ok'}`}>
          <p className="big">{ok}<small> / {queries.length}</small></p>
          <p>정상 쿼리</p>
        </div>
        <div className="block plain">
          <dl className="counts">
            <div><dt>실패</dt><dd>{fail}</dd></div>
            <div><dt>경고</dt><dd>{warn}</dd></div>
            <div><dt>점검 안 됨</dt><dd>{unchecked}</dd></div>
          </dl>
          {canEdit && <button type="button" className={worst ? undefined : 'primary'} onClick={() => checkAll.mutate()}
            disabled={checkAll.isPending || queries.every((query) => query.state === 'NO_BASELINE')}>
            {checkAll.isPending ? '점검 중' : '전체 다시 점검'}
          </button>}
          <ErrorMessage error={checkAll.error} />
        </div>
      </div>
    </section>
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
                <th scope="col">상태</th>
                <th scope="col">쿼리</th>
                <th scope="col" className="number">시간</th>
                <th scope="col" className="number">조회 행</th>
                <th scope="col">시간 추이</th>
                <th scope="col">마지막 점검</th>
              </tr>
            </thead>
            <tbody>
              {shown.map((query) => (
                <tr key={query.id}>
                  <td data-label="상태"><StateBadge state={query.state} /></td>
                  <td data-label="쿼리">
                    <Link className="name" to={`/queries/${query.id}`}>{query.name}</Link>
                    {query.reasons.map((reason) => <p key={reason} className="muted">{reason}</p>)}
                  </td>
                  <td data-label="시간" className="number">{formatRatio(query.timeRatio)}</td>
                  <td data-label="조회 행" className="number">{formatRatio(query.rowsRatio)}</td>
                  <td data-label="시간 추이"><Sparkline history={query.history} /></td>
                  <td data-label="마지막 점검" className="nowrap">{formatTime(query.checkedAt)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <p className="muted">시간과 조회 행은 기준 측정 대비 배율입니다.</p>
    </section>
  )
}

function Empty() {
  return (
    <section className="hero">
      <div className="block hero-main ok">
        <h1>감시할 쿼리를 등록하세요</h1>
        <p>정상일 때를 기준으로 재 두면, 변경 뒤에 느려진 쿼리와 고치는 방법을 찾아 줍니다.</p>
        <Link className="button primary" to="/queries">쿼리 등록하기</Link>
      </div>
      <div className="hero-side">
        <div className="block plain">
          <h2>샘플로 먼저 보기</h2>
          <p>프로젝트 루트에서 실행하면 샘플 쿼리 11개가 등록됩니다.</p>
          <pre>node --env-file=.env sample-app/register-queries.mjs</pre>
        </div>
      </div>
    </section>
  )
}
