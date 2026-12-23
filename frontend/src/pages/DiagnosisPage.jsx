import { useQuery } from '@tanstack/react-query'
import { Link, useParams, useSearchParams } from 'react-router'
import { api } from '../api/client.js'
import CabinetStage from '../cabinet/CabinetStage.jsx'
import { describeCabinets, describeDrawer } from '../cabinet/describe.js'
import { drawerOfFinding } from '../cabinet/model.js'
import Pager from '../cabinet/Pager.jsx'
import { useIndexes, usePages } from '../cabinet/useCabinets.js'
import CopyButton from '../components/CopyButton.jsx'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import FindingDetail from '../components/FindingDetail.jsx'
import { countByTable, countLabel, SEVERITIES } from '../findings.js'
import { formatCount, formatMs, formatTime } from '../format.js'

export default function DiagnosisPage() {
  const { id } = useParams()
  const diagnosis = useQuery({ queryKey: ['diagnosis', id], queryFn: () => api.diagnosis(id) })
  if (diagnosis.isPending) return <Loading />
  if (diagnosis.isError) return <ErrorMessage error={diagnosis.error} onRetry={diagnosis.refetch} />
  return <Report key={id} diagnosis={diagnosis.data} />
}

function Report({ diagnosis }) {
  const { report: { findings, basis, notes } } = diagnosis
  // 고른 문제와 거른 상태를 주소에 남겨, 새로 고치거나 링크를 공유해도 그대로 보이게 한다
  const [params, setParams] = useSearchParams()
  const connected = basis === 'DATABASE'
  const indexes = useIndexes(connected && findings.length > 0)
  const severity = params.get('severity') ?? ''
  const table = params.get('table') ?? ''
  const shown = findings.map((finding, index) => ({ finding, index }))
    .filter(({ finding }) => (!severity || finding.severity === severity) && (!table || finding.table === table))
  const chosen = params.get('f') ?? String(shown[0]?.index)
  const current = shown.find(({ index }) => String(index) === chosen)
  const { cabinets, shown: placed, ...paging } = usePages(indexes.data ?? [], findings.map((each) => each.table), current?.finding.table)
  const drawers = findings.map((finding) => drawerOfFinding(cabinets, finding))
  const focus = Math.max(0, placed.findIndex((each) => each.table === current?.finding.table))
  const picked = current && drawers[current.index]

  function update(changes) {
    setParams((previous) => {
      for (const [key, value] of Object.entries(changes)) {
        if (value === '') previous.delete(key)
        else previous.set(key, value)
      }
      return previous
    }, { replace: true })
  }

  function pickDrawer({ key }) {
    const index = findings.findIndex((_, each) => drawers[each]?.key === key)
    if (index < 0) return
    update({ f: index, severity: '', table: '' })
    requestAnimationFrame(() => document.getElementById(`finding-${index}`)?.scrollIntoView({ block: 'nearest' }))
  }

  return (
    <>
      {placed.length > 0 ? (
        <>
          <CabinetStage cabinets={placed} focus={focus} open={picked ? { [picked.key]: 0.62 } : {}} label={describeCabinets(placed)}
            tickets={drawers.map((drawer, index) => drawer && { key: drawer.key, text: index + 1, urgent: findings[index].severity === 'HIGH' }).filter(Boolean)}
            describe={(drawer) => describeFindings(drawer, findings.filter((_, index) => drawers[index]?.key === drawer.key))} onPick={pickDrawer}>
            <Overview diagnosis={diagnosis} />
          </CabinetStage>
          <Pager {...paging} />
        </>
      ) : <Overview diagnosis={diagnosis} />}
      {notes.length > 0 && <aside className="notes" aria-label="결과를 읽을 때 알아둘 점"><ul>{notes.map((note) => <li key={note}>{note}</li>)}</ul></aside>}
      {findings.length > 0 && <Findings findings={findings} shown={shown} current={current} connected={connected} severity={severity} table={table} update={update} />}
    </>
  )
}

function describeFindings(drawer, own) {
  return own.length ? `${drawer.name}: ${own.map(({ title }) => title).join(', ')}` : describeDrawer(drawer)
}

function Overview({ diagnosis: { name, createdAt, createdBy, report } }) {
  const { findings, kind, basis, files, tables, queries, unsupported } = report
  const count = (key) => findings.filter(({ severity }) => severity === key).length
  const read = [kind === 'PROJECT' && `파일 ${formatCount(files)}개`, `테이블 ${formatCount(tables)}개`, `쿼리 ${formatCount(queries)}개`].filter(Boolean).join(', ')
  return (
    <header className="page-head say">
      <Link to="/diagnose">진단 목록으로 돌아가기</Link>
      <h1>{findings.length === 0 ? '찾은 문제가 없습니다' : `고칠 곳 ${formatCount(findings.length)}개`}</h1>
      {findings.length > 0 && <p>{countLabel({ high: count('HIGH'), medium: count('MEDIUM'), low: count('LOW') })}. {read}를 살펴봤습니다.</p>}
      {findings.length === 0 && <p>{read}를 살펴봤습니다.</p>}
      <p className="muted">{name}, {formatTime(createdAt)}, {createdBy}. {basis === 'DATABASE' ? '연결된 DB의 실제 인덱스와 행 수로 판단했습니다.' : '프로젝트 안의 테이블 정의로 판단했습니다.'}
        {unsupported > 0 && ` 쿼리 ${formatCount(unsupported)}개는 해석하지 못해 뺐습니다.`}</p>
    </header>
  )
}

/** 문제를 한 줄씩 놓고, 고른 줄 아래에 원인과 해결 방법을 펼친다. */
function Findings({ findings, shown, current, connected, severity, table, update }) {
  const count = (key) => findings.filter((each) => each.severity === key).length
  const ddl = shown.map(({ finding }) => finding.ddl).filter(Boolean)
  return (
    <section aria-label="찾은 문제">
      <div className="row">
        <div className="segmented" role="group" aria-label="심각도로 거르기">
          <button type="button" aria-pressed={!severity} onClick={() => update({ severity: '', f: '' })}>전체 {findings.length}</button>
          {Object.entries(SEVERITIES).map(([key, { label }]) => (
            <button key={key} type="button" aria-pressed={severity === key} onClick={() => update({ severity: key, f: '' })}>
              {label} {count(key)}
            </button>
          ))}
        </div>
        <div className="row">
          <select aria-label="테이블로 거르기" value={table} onChange={(event) => update({ table: event.target.value, f: '' })}>
            <option value="">모든 테이블</option>
            {countByTable(findings).map(({ table: each, HIGH, MEDIUM, LOW }) => <option key={each} value={each}>{each} ({HIGH + MEDIUM + LOW})</option>)}
          </select>
          {ddl.length > 1 && <CopyButton className="" label={`SQL ${ddl.length}개 모두 복사`} text={ddl.map((each) => `${each};`).join('\n')} />}
        </div>
      </div>
      {shown.length === 0 && <p className="empty">조건에 맞는 문제가 없습니다.</p>}
      <ol className="findings">
        {shown.map(({ finding, index }) => {
          const opened = index === current?.index
          return (
            <li key={index} id={`finding-${index}`}>
              <button type="button" aria-expanded={opened} onClick={() => update({ f: opened ? 'none' : index })}>
                <span>{index + 1}</span>
                <span className={finding.severity === 'HIGH' ? 'fail' : undefined}>{SEVERITIES[finding.severity].label}</span>
                <strong>{finding.title}</strong>
                <span className="where">{summarize(finding)}</span>
                <span className="where">{finding.table}</span>
              </button>
              {opened && <FindingDetail finding={finding} connected={connected} />}
            </li>
          )
        })}
      </ol>
    </section>
  )
}

function summarize({ places, placeCount }) {
  const ms = places.reduce((sum, { stats }) => sum + (stats?.totalMs ?? 0), 0)
  const first = places[0] && (places[0].line > 0 ? `${places[0].source}:${places[0].line}` : places[0].source)
  return [first, placeCount > 1 && `외 ${placeCount - 1}곳`, ms > 0 && `합계 ${formatMs(ms)}`].filter(Boolean).join(', ')
}
