import { useQuery } from '@tanstack/react-query'
import { useRef, useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { useNoDatabase } from '../api/useHealth.js'
import { useCanEdit } from '../api/useSession.js'
import CodeBlock from '../components/CodeBlock.jsx'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import Icon from '../components/Icon.jsx'
import SeverityBar from '../components/SeverityBar.jsx'
import { countLabel } from '../findings.js'
import { formatCount, formatTime } from '../format.js'
import { TableHeader, TableBody, TableRow, TableHeaderCell, TableCell, Table } from '@astryxdesign/core/Table'
import { ProgressBar } from '@astryxdesign/core/ProgressBar'
import { EmptyState } from '@astryxdesign/core/EmptyState'
import Button from '../components/Button.jsx'

const MAX_BYTES = 50 * 1024 * 1024

export default function DiagnosePage() {
  const recent = useQuery({ queryKey: ['diagnoses'], queryFn: api.diagnoses })
  const canEdit = useCanEdit()

  return (
    <>
      <header className="page-head">
        <h1>프로젝트와 DB 진단</h1>
        <p className="prose">쿼리와 인덱스를 분석해 느린 조회의 원인과 수정 SQL을 보여줍니다. 찾은 쿼리는 실행하지 않고 DB도 바꾸지 않습니다.</p>
      </header>
      {canEdit ? <Inputs /> : <p className="muted">보기 권한이라 지난 진단 결과만 볼 수 있습니다.</p>}
      <section>
        <h2>지난 진단</h2>
        {recent.isPending && <Loading />}
        <ErrorMessage error={recent.error} onRetry={recent.refetch} />
        {recent.data?.length === 0 && <EmptyState title="아직 진단한 기록이 없습니다." isCompact />}
        {recent.data?.length > 0 && <Recent diagnoses={recent.data} />}
      </section>
    </>
  )
}

function Inputs() {
  const navigate = useNavigate()
  const onSuccess = ({ id }) => navigate(`/diagnose/${id}`)
  const project = useAction(async (file) => {
    if (!/\.(zip|sql)$/i.test(file.name)) throw new Error('.zip이나 .sql 파일을 올리세요. 프로젝트는 폴더를 zip으로 압축하면 됩니다.')
    if (file.size > MAX_BYTES) throw new Error('50MB까지 올릴 수 있습니다. node_modules나 빌드 결과를 빼고 압축하세요.')
    return api.diagnoseProject(file)
  }, { onSuccess })
  const database = useAction(api.diagnoseDatabase, { onSuccess })
  const busy = project.isPending || database.isPending
  const noDatabase = useNoDatabase()

  return (
    <div className="inputs">
      <section className="input-card">
        <h2>프로젝트나 스키마 파일</h2>
        <DropZone busy={busy} pending={project.isPending} onFile={project.mutate} />
        <ErrorMessage error={project.error} />
        <p className="muted">Java·Kotlin(JPA, MyBatis), Python, JavaScript·TypeScript, PHP, Go, Ruby, C#의 SQL과 DDL을 읽습니다. 올린 파일은 저장하지 않고, 결과에 담긴 쿼리만 남깁니다.</p>
        <DbFiles />
      </section>
      <section className="input-card">
        <h2>연결된 DB</h2>
        <p>팀에 연결된 DB의 테이블과 인덱스, 쿼리 실행 통계를 읽어 실행 시간과 심각도를 함께 따진 순서로 보여줍니다.</p>
        <Button variant="primary" disabled={busy || noDatabase} onClick={() => database.mutate()} label={database.isPending ? '분석 중' : 'DB 진단하기'} />
        {noDatabase && <p className="muted">DB를 연결하면 쓸 수 있습니다. 파일 진단은 지금도 됩니다.</p>}
        {database.isPending && <ProgressBar className="progress" label="진행 중" isLabelHidden isIndeterminate />}
        <ErrorMessage error={database.error} />
      </section>
    </div>
  )
}

/** DB에 접속하지 않고 크기와 실행 시간을 알려주는 방법. 담당자가 직접 실행해 파일로 만든다. */
function DbFiles() {
  return (
    <details>
      <summary>DB 접속 없이 크기와 실행 시간 반영하기</summary>
      <p className="muted">DB 담당자가 아래를 직접 실행해 나온 파일을 소스와 함께 zip에 넣으세요. 접속 정보와 테이블 안의 데이터는 필요 없습니다. 쉼표나 탭으로 구분한 파일이면 됩니다.</p>
      <p>rowcounts.csv: 작은 테이블의 문제를 낮춥니다.</p>
      <CodeBlock label="PostgreSQL (psql)" code={"\\copy (SELECT c.relname, c.reltuples::bigint FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'public' AND c.relkind = 'r' AND c.reltuples >= 0) TO 'rowcounts.csv' CSV"} />
      <CodeBlock label="MySQL (mysql -B -N)" code="SELECT TABLE_NAME, TABLE_ROWS FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_TYPE = 'BASE TABLE';" />
      <p>querystats.csv: 오래 걸리는 문제를 위로 올립니다.</p>
      <CodeBlock label="PostgreSQL (psql, pg_stat_statements)" code={"\\copy (SELECT query, calls, total_exec_time AS total_ms, rows AS rows_sent FROM pg_stat_statements ORDER BY total_exec_time DESC LIMIT 200) TO 'querystats.csv' CSV HEADER"} />
      <CodeBlock label="MySQL (mysql -B)" code="SELECT DIGEST_TEXT AS query, COUNT_STAR AS calls, SUM_TIMER_WAIT / 1e9 AS total_ms, SUM_ROWS_EXAMINED AS rows_examined, SUM_ROWS_SENT AS rows_sent FROM performance_schema.events_statements_summary_by_digest WHERE SCHEMA_NAME = DATABASE() ORDER BY SUM_TIMER_WAIT DESC LIMIT 200;" />
    </details>
  )
}

function DropZone({ busy, pending, onFile }) {
  const input = useRef(null)
  const [over, setOver] = useState(false)

  function drop(event) {
    event.preventDefault()
    setOver(false)
    if (!busy && event.dataTransfer.files[0]) onFile(event.dataTransfer.files[0])
  }

  function pick(event) {
    if (event.target.files[0]) onFile(event.target.files[0])
    // 같은 파일을 고쳐 다시 골라도 change가 일어나게 한다
    event.target.value = ''
  }

  return (
    <div className={`drop ${over ? 'over' : ''}`} onDragOver={(event) => { event.preventDefault(); setOver(true) }} onDragLeave={() => setOver(false)} onDrop={drop}>
      <Icon name="upload" />
      <p><strong>{pending ? '프로젝트를 분석하고 있습니다' : 'zip이나 .sql 파일을 여기에 놓으세요'}</strong></p>
      {pending ? <ProgressBar className="progress" label="진행 중" isLabelHidden isIndeterminate /> : <Button variant="primary" label="파일 고르기" disabled={busy} onClick={() => input.current.click()} />}
      <input ref={input} type="file" accept=".zip,.sql" aria-label="진단할 파일" className="visually-hidden" tabIndex={-1} disabled={busy} onChange={pick} />
    </div>
  )
}

function Recent({ diagnoses }) {
  const most = Math.max(...diagnoses.map(({ high, medium, low }) => high + medium + low))
  return (
    <Table className="stack">
        <TableHeader><TableRow><TableHeaderCell scope="col">대상</TableHeaderCell><TableHeaderCell scope="col">찾은 문제</TableHeaderCell><TableHeaderCell scope="col" className="number">분석한 쿼리</TableHeaderCell><TableHeaderCell scope="col">진단한 사람</TableHeaderCell><TableHeaderCell scope="col">시각</TableHeaderCell></TableRow></TableHeader>
        <TableBody>
          {diagnoses.map((each) => (
            <TableRow key={each.id}>
              <TableHeaderCell scope="row"><Link className="name" to={`/diagnose/${each.id}`}>{each.name}</Link></TableHeaderCell>
              <TableCell data-label="찾은 문제"><div>{countLabel(each) ?? '없음'}<SeverityBar high={each.high} medium={each.medium} low={each.low} most={most} /></div></TableCell>
              <TableCell data-label="분석한 쿼리" className="number">{formatCount(each.queries)}</TableCell>
              <TableCell data-label="진단한 사람">{each.createdBy}</TableCell>
              <TableCell data-label="시각" className="time">{formatTime(each.createdAt)}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
  )
}
