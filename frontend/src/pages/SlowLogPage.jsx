import { useState } from 'react'
import { Link } from 'react-router'
import { api } from '../api/client.js'
import { registerWithBaseline } from '../api/register.js'
import { useAction } from '../api/useAction.js'
import { useNoDatabase } from '../api/useHealth.js'
import { ErrorMessage } from '../components/Feedback.jsx'
import { formatCount, formatMs } from '../format.js'
import { TableHeader, TableBody, TableRow, TableHeaderCell, TableCell, Table } from '@astryxdesign/core/Table'
import { ProgressBar } from '@astryxdesign/core/ProgressBar'
import { EmptyState } from '@astryxdesign/core/EmptyState'
import { TextInput } from '@astryxdesign/core/TextInput'
import Button from '../components/Button.jsx'

const MAX_BYTES = 50 * 1024 * 1024

export default function SlowLogPage() {
  const [file, setFile] = useState(null)
  const noDatabase = useNoDatabase()
  const read = useAction(async (each) => {
    if (each.size > MAX_BYTES) throw new Error('50MB까지 읽을 수 있습니다. 최근 기록만 잘라서 올리세요.')
    return api.readSlowLog(each)
  })

  function submit(event) {
    event.preventDefault()
    read.mutate(file)
  }

  return (
    <>
      <Link to="/queries">쿼리 관리로 돌아가기</Link>
      <div className="split form-split">
        <div className="guide">
          <h1>느린 쿼리 가져오기</h1>
          <p>MySQL·MariaDB 슬로우 쿼리 로그를 올리면 비슷한 쿼리끼리 묶어, 시간을 많이 쓴 순서로 보여 줍니다. 감시할 쿼리를 골라 등록하세요.</p>
          <p>로그 파일의 위치는 <code>SHOW VARIABLES LIKE &apos;slow_query_log_file&apos;</code>로 찾습니다. 올린 파일은 저장하지 않습니다.</p>
          <p className="muted">PostgreSQL 로그는 아직 읽지 못합니다. PostgreSQL 팀은 진단 화면의 DB 진단으로 느린 쿼리를 찾으세요.</p>
        </div>
        <form className="form" onSubmit={submit}>
          <label>
            로그 파일 (50MB까지)
            <input type="file" onChange={(event) => setFile(event.target.files[0] ?? null)} />
          </label>
          <div className="row start">
            <Button type="submit" variant="primary" disabled={noDatabase || !file || read.isPending} label={read.isPending ? '읽는 중' : '파일 읽기'} />
          </div>
          {read.isPending && <ProgressBar className="progress" label="진행 중" isLabelHidden isIndeterminate />}
          {noDatabase && <p className="muted">DB를 연결하면 읽을 수 있습니다.</p>}
          <ErrorMessage error={read.error} />
        </form>
      </div>
      {read.isSuccess && <Result key={read.submittedAt} result={read.data} />}
    </>
  )
}

function Result({ result }) {
  const { read, notSelect, unsupported, truncated, groups } = result
  return (
    <section>
      <h2>읽은 결과</h2>
      <dl className="sheet columns">
        <div><dt>읽은 기록</dt><dd>{formatCount(read)}건</dd></div>
        <div><dt>SELECT 아님</dt><dd>{formatCount(notSelect)}건 제외</dd></div>
        <div><dt>감시할 수 없음</dt><dd>{formatCount(unsupported)}건 제외</dd></div>
      </dl>
      {truncated && <p className="muted">쿼리 종류가 많아 일부를 뺐습니다.</p>}
      {groups.length === 0
        ? <EmptyState title={read === 0 ? '슬로우 쿼리 기록을 찾지 못했습니다. 파일을 확인하세요.' : '감시할 수 있는 쿼리가 없습니다.'} isCompact />
        : <GroupForm groups={groups} />}
    </section>
  )
}

/** 고른 쿼리를 하나씩 등록한다. 하나가 실패해도 나머지는 계속한다. */
function GroupForm({ groups }) {
  const [drafts, setDrafts] = useState(() => groups.map(({ params }) => ({
    selected: false, name: '', values: params.map(({ value }) => (value == null ? '' : String(value))),
  })))
  // 줄마다 { query, error }. query가 있으면 등록은 된 것이라 다시 보내지 않는다
  const [results, setResults] = useState({})
  const picked = groups.map((_, index) => index).filter((index) => drafts[index].selected && !results[index]?.query)
  const register = useAction(async () => {
    for (const index of picked) {
      const { sql, params } = groups[index]
      const { name, values } = drafts[index]
      let outcome
      try {
        outcome = await registerWithBaseline({ name: name.trim(), sql, params: params.map(({ type }, at) => (type === 'number' ? toNumber(values[at]) : values[at])) })
      } catch (error) {
        outcome = { error }
      }
      setResults((previous) => ({ ...previous, [index]: outcome }))
    }
  })
  const change = (index, patch) => setDrafts((previous) => previous.map((draft, at) => (at === index ? { ...draft, ...patch } : draft)))

  function submit(event) {
    event.preventDefault()
    register.mutate()
  }

  return (
    <form className="import" onSubmit={submit}>
      <Table className="stack">
          <TableHeader>
            <TableRow>
              <TableHeaderCell scope="col">쿼리</TableHeaderCell>
              <TableHeaderCell scope="col" className="number">횟수</TableHeaderCell>
              <TableHeaderCell scope="col" className="number">합계 시간</TableHeaderCell>
              <TableHeaderCell scope="col" className="number">평균</TableHeaderCell>
              <TableHeaderCell scope="col" className="number">최대</TableHeaderCell>
              <TableHeaderCell scope="col" className="number">평균 조회 행</TableHeaderCell>
            </TableRow>
          </TableHeader>
          <TableBody>
            {groups.map((group, index) => (
              <TableRow key={`${group.schema} ${group.sql}`}>
                <TableHeaderCell scope="row">
                  <GroupCell group={group} number={index + 1} draft={drafts[index]} result={results[index]} busy={register.isPending} onChange={(patch) => change(index, patch)} />
                </TableHeaderCell>
                <TableCell data-label="횟수" className="number">{formatCount(group.count)}</TableCell>
                <TableCell data-label="합계 시간" className="number">{formatMs(group.totalMs)}</TableCell>
                <TableCell data-label="평균" className="number">{formatMs(group.avgMs)}</TableCell>
                <TableCell data-label="최대" className="number">{formatMs(group.maxMs)}</TableCell>
                <TableCell data-label="평균 조회 행" className="number">{formatCount(group.avgRows)}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      <div className="row start">
        <Button type="submit" variant="primary" disabled={picked.length === 0 || register.isPending}
          label={register.isPending ? '등록하고 기준 측정 중' : `고른 쿼리 ${picked.length}개 등록하고 기준 측정`} />
        <span className="muted">지금 속도가 기준이 됩니다. 이미 느린 쿼리는 상세 화면에서 판정 기준을 따로 정하세요.</span>
      </div>
    </form>
  )
}

function GroupCell({ group, number, draft, result, busy, onChange }) {
  const { sql, params, schema, otherSchema, registeredId, registeredName } = group
  if (result?.query || registeredId || otherSchema) {
    return (
      <>
        <code className="sql-line">{sql}</code>
        {result?.query && <p role="status">등록했습니다. <Link to={`/queries/${result.query.id}`}>{result.query.name} 보기</Link></p>}
        {!result && registeredId && <p className="muted">이미 감시 중입니다. <Link to={`/queries/${registeredId}`}>{registeredName} 보기</Link></p>}
        {!result && !registeredId && <p className="muted">팀이 감시하는 스키마가 아니라 등록할 수 없습니다{schema && ` (${schema})`}.</p>}
        <ErrorMessage error={result?.error} />
      </>
    )
  }
  const { selected, name, values } = draft
  return (
    <>
      <label className="pick">
        <input type="checkbox" checked={selected} disabled={busy} aria-label={`${number}번 쿼리 고르기`} onChange={(event) => onChange({ selected: event.target.checked })} />
        <code className={selected ? undefined : 'sql-line'}>{sql}</code>
      </label>
      {selected && (
        <fieldset className="form" disabled={busy}>
          <legend className="visually-hidden">{number}번 쿼리 등록 정보</legend>
          <div className="fields">
            <TextInput label="이름" value={name} onChange={(value) => onChange({ name: value })} maxLength={100} pattern=".*\S.*" title="이름을 쓰세요" required />
            {params.map(({ type, masked }, index) => (
              <TextInput key={index} label={`${index + 1}번째 값${masked ? ' (가려짐)' : ''}`} type={type} step={type === 'number' ? 'any' : undefined}
                value={values[index]} required={masked || type === 'number'} placeholder={masked ? '직접 채우세요' : undefined}
                onChange={(next) => onChange({ values: values.map((value, at) => (at === index ? next : value)) })} />
            ))}
          </div>
          {params.some(({ masked }) => masked) && <p className="muted">개인정보일 수 있는 값은 가렸습니다. 시험에 쓸 값을 넣으세요.</p>}
        </fieldset>
      )}
      <ErrorMessage error={result?.error} />
    </>
  )
}

function toNumber(text) {
  const number = Number(text)
  if (Number.isInteger(number) && !Number.isSafeInteger(number)) throw new Error(`${text}은(는) 너무 커서 정확히 보낼 수 없습니다.`)
  return number
}
