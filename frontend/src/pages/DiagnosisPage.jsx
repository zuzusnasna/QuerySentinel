import { useQuery } from '@tanstack/react-query'
import { useRef } from 'react'
import { Link, useParams, useSearchParams } from 'react-router'
import { api } from '../api/client.js'
import CopyButton from '../components/CopyButton.jsx'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import FindingDetail from '../components/FindingDetail.jsx'
import Icon from '../components/Icon.jsx'
import SeverityBar from '../components/SeverityBar.jsx'
import { countByTable, findingIcon, SEVERITIES } from '../findings.js'
import { formatCount, formatMs, formatTime } from '../format.js'

export default function DiagnosisPage() {
  const { id } = useParams()
  const diagnosis = useQuery({ queryKey: ['diagnosis', id], queryFn: () => api.diagnosis(id) })
  if (diagnosis.isPending) return <Loading />
  if (diagnosis.isError) return <ErrorMessage error={diagnosis.error} onRetry={diagnosis.refetch} />
  const { report } = diagnosis.data
  return (
    <>
      <Overview diagnosis={diagnosis.data} />
      {report.notes.length > 0 && <aside className="notes" aria-label="결과를 읽을 때 알아둘 점"><ul>{report.notes.map((note) => <li key={note}>{note}</li>)}</ul></aside>}
      {report.findings.length > 0 && <Workbench key={id} report={report} />}
    </>
  )
}

function Overview({ diagnosis: { name, createdAt, createdBy, report } }) {
  const { findings, kind, basis, files, tables, queries, unsupported } = report
  const high = findings.filter(({ severity }) => severity === 'HIGH').length
  const steps = [kind === 'PROJECT' && ['읽은 파일', files], ['테이블', tables], ['분석한 쿼리', queries], ['찾은 문제', findings.length]].filter(Boolean)
  return (
    <header className="page-head">
      <Link to="/diagnose">진단 목록으로 돌아가기</Link>
      <div className="row">
        <div>
          <h1>{findings.length === 0 ? '찾은 문제가 없습니다' : high ? `먼저 고칠 문제가 ${high}건 있습니다` : `살펴볼 문제가 ${findings.length}건 있습니다`}</h1>
          <p className="muted">{name}, {formatTime(createdAt)}, {createdBy}. {basis === 'DATABASE' ? '연결된 DB의 실제 인덱스와 행 수로 판단했습니다.' : '프로젝트 안의 테이블 정의로 판단했습니다.'}</p>
        </div>
        <dl className="funnel">{steps.map(([label, value]) => <div key={label}><dt>{label}</dt><dd>{formatCount(value)}</dd></div>)}</dl>
      </div>
      {unsupported > 0 && <p className="muted">쿼리 {formatCount(unsupported)}개는 해석하지 못해 뺐습니다.</p>}
    </header>
  )
}

/** 왼쪽에서 문제를 고르면 오른쪽에 원인과 해결 방법이 나온다. 좁은 화면에서는 한쪽씩 보인다. */
function Workbench({ report: { findings, basis } }) {
  // 고른 문제와 거른 상태를 주소에 남겨, 새로 고치거나 링크를 공유해도 그대로 보이게 한다
  const [params, setParams] = useSearchParams()
  const heading = useRef(null)
  const severity = params.get('severity') ?? ''
  const table = params.get('table') ?? ''
  const shown = findings.map((finding, index) => ({ finding, index }))
    .filter(({ finding }) => (!severity || finding.severity === severity) && (!table || finding.table === table))
  const picked = shown.find(({ index }) => String(index) === params.get('f'))
  const current = picked ?? shown[0]
  const count = (key) => findings.filter((each) => each.severity === key).length
  const ddl = shown.map(({ finding }) => finding.ddl).filter(Boolean)

  function update(changes) {
    setParams((previous) => {
      for (const [key, value] of Object.entries(changes)) {
        if (value === '') previous.delete(key)
        else previous.set(key, value)
      }
      return previous
    }, { replace: true })
  }

  function pick(index) {
    update({ f: index })
    // 좁은 화면에서는 목록이 사라지므로 초점을 내용으로 옮긴다
    if (window.matchMedia?.('(max-width: 960px)').matches) requestAnimationFrame(() => heading.current?.focus())
  }

  return (
    <div className={`bench ${picked ? 'picked' : ''}`}>
      <section className="bench-list" aria-label="찾은 문제">
        <div className="segmented" role="group" aria-label="심각도로 거르기">
          <button type="button" aria-pressed={!severity} onClick={() => update({ severity: '', f: '' })}>전체 {findings.length}</button>
          {Object.entries(SEVERITIES).map(([key, { label }]) => (
            <button key={key} type="button" aria-pressed={severity === key} onClick={() => update({ severity: key, f: '' })}>
              {label} {count(key)}
            </button>
          ))}
        </div>
        <SeverityBar high={count('HIGH')} medium={count('MEDIUM')} low={count('LOW')} />
        <select aria-label="테이블로 거르기" value={table} onChange={(event) => update({ table: event.target.value, f: '' })}>
          <option value="">모든 테이블</option>
          {countByTable(findings).map(({ table: each, HIGH, MEDIUM, LOW }) => <option key={each} value={each}>{each} ({HIGH + MEDIUM + LOW})</option>)}
        </select>
        {shown.length === 0 && <p className="empty">조건에 맞는 문제가 없습니다.</p>}
        <ol>
          {shown.map(({ finding, index }) => (
            <li key={index}>
              <button type="button" className={SEVERITIES[finding.severity].tone} aria-current={index === current?.index || undefined} onClick={() => pick(index)}>
                <strong>{finding.title}</strong>
                <span><span className="visually-hidden">{SEVERITIES[finding.severity].label}, </span>{summarize(finding)}</span>
                <Icon name={findingIcon(finding)} />
              </button>
            </li>
          ))}
        </ol>
        {ddl.length > 1 && <CopyButton className="" label={`SQL ${ddl.length}개 모두 복사`} text={ddl.map((each) => `${each};`).join('\n')} />}
      </section>
      {current && (
        <div className="bench-detail">
          <button type="button" className="small back" onClick={() => update({ f: '' })}>문제 목록으로</button>
          <FindingDetail key={current.index} finding={current.finding} connected={basis === 'DATABASE'} headingRef={heading} />
        </div>
      )}
    </div>
  )
}

function summarize({ table, places, placeCount }) {
  const ms = places.reduce((sum, { stats }) => sum + (stats?.totalMs ?? 0), 0)
  return [table, placeCount > 0 && `쿼리 ${placeCount}개`, ms > 0 && `합계 ${formatMs(ms)}`].filter(Boolean).join(', ')
}
