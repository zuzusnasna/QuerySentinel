import { useQuery } from '@tanstack/react-query'
import { Link, useParams, useSearchParams } from 'react-router'
import { api } from '../api/client.js'
import CopyButton from '../components/CopyButton.jsx'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import FindingCard from '../components/FindingCard.jsx'
import { countByTable, SEVERITIES } from '../findings.js'
import { formatCount, formatTime } from '../format.js'

const MAX_TABLES = 8

export default function DiagnosisPage() {
  const { id } = useParams()
  const diagnosis = useQuery({ queryKey: ['diagnosis', id], queryFn: () => api.diagnosis(id) })
  // 거른 상태를 주소에 남겨, 새로 고치거나 링크를 공유해도 그대로 보이게 한다
  const [params, setParams] = useSearchParams()
  if (diagnosis.isPending) return <Loading />
  if (diagnosis.isError) return <ErrorMessage error={diagnosis.error} onRetry={diagnosis.refetch} />

  const { name, createdAt, createdBy, report } = diagnosis.data
  const { findings, notes } = report
  const severity = params.get('severity')
  const table = params.get('table')
  const shown = findings.filter((each) => (!severity || each.severity === severity) && (!table || each.table === table))
  const ddl = shown.map((each) => each.ddl).filter(Boolean)

  function update(key, value) {
    setParams((previous) => {
      if (value) previous.set(key, value)
      else previous.delete(key)
      return previous
    }, { replace: true })
  }

  return (
    <>
      <Overview name={name} createdAt={createdAt} createdBy={createdBy} report={report} table={table} onTable={(each) => update('table', each)} />
      {notes.length > 0 && <aside className="notes" aria-label="결과를 읽을 때 알아둘 점"><ul>{notes.map((note) => <li key={note}>{note}</li>)}</ul></aside>}
      {findings.length > 0 && (
        <section>
          <div className="row">
            <div className="segmented" role="group" aria-label="심각도로 거르기">
              <button type="button" aria-pressed={!severity} onClick={() => update('severity', '')}>전체 {findings.length}</button>
              {Object.entries(SEVERITIES).map(([key, { label }]) => (
                <button key={key} type="button" aria-pressed={severity === key} onClick={() => update('severity', key)}>
                  {label} {findings.filter((each) => each.severity === key).length}
                </button>
              ))}
            </div>
            {table && <button type="button" className="small" onClick={() => update('table', '')}>{table}만 보는 중, 모두 보기</button>}
            {ddl.length > 1 && <CopyButton className="" label={`인덱스 SQL ${ddl.length}개 복사`} text={ddl.map((each) => `${each};`).join('\n')} />}
          </div>
          {shown.length === 0 && <p className="empty">조건에 맞는 문제가 없습니다.</p>}
          {shown.map((finding, index) => <FindingCard key={`${finding.code} ${finding.table} ${index}`} finding={finding} open={index === 0} connected={report.basis === 'DATABASE'} />)}
        </section>
      )}
    </>
  )
}

function Overview({ name, createdAt, createdBy, report, table, onTable }) {
  const { findings, kind, basis, files, tables, queries, unsupported } = report
  const high = findings.filter(({ severity }) => severity === 'HIGH').length
  const byTable = countByTable(findings)
  const most = Math.max(...byTable.map(({ HIGH, MEDIUM, LOW }) => HIGH + MEDIUM + LOW))
  return (
    <section className="hero">
      <div className="verdict">
        <Link to="/diagnose">진단 목록으로 돌아가기</Link>
        <h1>{findings.length === 0 ? '찾은 문제가 없습니다' : high ? `먼저 고칠 문제가 ${high}건 있습니다` : `살펴볼 문제가 ${findings.length}건 있습니다`}</h1>
        <p><strong>{name}</strong>, {formatTime(createdAt)}, {createdBy}</p>
        <dl className="figures">
          <div><dt>본 쿼리</dt><dd>{formatCount(queries)}</dd></div>
          <div><dt>테이블</dt><dd>{formatCount(tables)}</dd></div>
          {kind === 'PROJECT' && <div><dt>파일</dt><dd>{formatCount(files)}</dd></div>}
          {unsupported > 0 && <div><dt>해석 못 한 쿼리</dt><dd>{formatCount(unsupported)}</dd></div>}
        </dl>
        <p>{basis === 'DATABASE' ? '연결된 DB의 실제 인덱스와 행 수로 판단했습니다.' : '프로젝트 안의 테이블 정의로 판단했습니다.'}</p>
      </div>
      {byTable.length > 0 && (
        <figure className="by-table">
          <figcaption>
            <strong>문제가 모인 테이블</strong>
            <span className="keys">{Object.entries(SEVERITIES).map(([key, { label, tone }]) => <span key={key} className={`key ${tone}`}>{label}</span>)}</span>
          </figcaption>
          <ul>
            {byTable.slice(0, MAX_TABLES).map(({ table: each, ...counts }) => (
              <li key={each}>
                <button type="button" aria-pressed={table === each} onClick={() => onTable(table === each ? '' : each)}
                  aria-label={`${each}만 보기: ${Object.entries(SEVERITIES).map(([key, { label }]) => `${label} ${counts[key]}`).join(', ')}`}>
                  <span>{each}</span>
                  <span className="bar">
                    <span style={{ width: `${((counts.HIGH + counts.MEDIUM + counts.LOW) / most) * 100}%` }}>
                      {Object.entries(SEVERITIES).map(([key, { tone }]) => counts[key] > 0 && <i key={key} className={tone} style={{ flexGrow: counts[key] }} />)}
                    </span>
                  </span>
                  <span className="count">{counts.HIGH + counts.MEDIUM + counts.LOW}</span>
                </button>
              </li>
            ))}
          </ul>
          {byTable.length > MAX_TABLES && <p>이 밖에 테이블 {byTable.length - MAX_TABLES}개에도 문제가 있습니다.</p>}
        </figure>
      )}
    </section>
  )
}
