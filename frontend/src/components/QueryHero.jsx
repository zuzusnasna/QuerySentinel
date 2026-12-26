import { Link } from 'react-router'
import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { useCanEdit } from '../api/useSession.js'
import { isInProgress } from '../api/verification.js'
import CabinetStage from '../cabinet/CabinetStage.jsx'
import { describeCabinets } from '../cabinet/describe.js'
import { drawersOf, drawersOfPlan, homeTable, indexOfDdl, toCabinets, withSlot } from '../cabinet/model.js'
import { useIndexes } from '../cabinet/useCabinets.js'
import { formatCount, formatMs, formatRatio } from '../format.js'
import { isUnproven, suggestionTitle } from '../suggestions.js'
import CodeBlock from './CodeBlock.jsx'
import { ErrorMessage } from './Feedback.jsx'
import StateBadge from './StateBadge.jsx'
import { TableHeader, TableBody, TableRow, TableHeaderCell, TableCell, Table } from '@astryxdesign/core/Table'
import Button from './Button.jsx'

/** 왼쪽에 쿼리가 읽는 캐비닛을, 오른쪽에 결론과 추천 수정안을 놓는다. children은 점검 버튼 */
export default function QueryHero({ name, state, data, suggestions, children }) {
  const { baseline, current, check, missingIndexes } = data
  const fix = suggestions.find((each) => each.type !== 'CACHE' && each.guardStatus !== 'REJECTED' && !each.superseded && !isUnproven(each))
  const { verification } = fix ?? {}
  return (
    <div className="det">
      <Stage name={name} data={data} fix={fix} />
      <div className="txt">
        <header className="page-head">
          <Link to="/">대시보드로 돌아가기</Link>
          <div className="row start"><h1>{name}</h1><StateBadge state={state} /></div>
          {check?.timeRatio >= 1.5 && <p>기준보다 {formatRatio(check.timeRatio)} 걸립니다.</p>}
          {baseline && !current && <p>기준만 측정했습니다. &lsquo;다시 점검&rsquo;을 누르면 현재 상태와 비교합니다.</p>}
        </header>
        {children}
        {baseline && <Measurements baseline={baseline} current={current} verification={isInProgress(verification) ? null : verification} />}
        {check && (
          <section>
            <h2>{check.status === 'OK' ? '판정' : '원인'}</h2>
            {check.reasons.map((reason) => <p key={reason}>{reason}</p>)}
            {check.reasons.length === 0 && <p>기준과 비교해 느려지지 않았습니다.</p>}
            {missingIndexes.map((index) => (
              <p key={index.name}>기준 때 있던 인덱스가 사라졌습니다: <code>{index.name} ({index.columns.join(', ')})</code></p>
            ))}
          </section>
        )}
        {fix && <FirstFix key={fix.id} fix={fix} />}
      </div>
    </div>
  )
}

function Stage({ name, data: { baseline, current }, fix }) {
  const indexes = useIndexes(Boolean(baseline))
  if (!indexes.data?.length) return null
  const index = indexOfDdl(fix?.ddl)
  const cabinets = toCabinets(withSlot(indexes.data, index), [name])
  const home = cabinets.find(({ table }) => table === homeTable(cabinets, name))
  if (!home) return null
  // 가운데 테이블의 왼쪽에 둘, 오른쪽에 하나를 두어 비스듬히 봐도 방이 비지 않게 한다
  const others = cabinets.filter((each) => each !== home).slice(0, 3)
  const shown = [...others.slice(0, 2), home, ...others.slice(2)]
  const running = isInProgress(fix?.verification)
  const tried = !running && fix?.verification?.status === 'VERIFIED' && index ? fix.verification.after : null
  const measured = current ?? baseline
  const full = measured.plan.filter(({ accessType }) => accessType === 'index').map(({ key }) => key)
  const open = tried ? drawersOfPlan(shown, tried.plan) : drawersOf(shown, name, full)
  const rows = tried ?? measured
  return (
    <CabinetStage close cabinets={shown} focus={shown.indexOf(home)} open={open} inserted={tried && index.key}
      reading={running ? Object.keys(open)[0] : null} label={describeCabinets([home])}>
      {!rows.rowsPartial && rows.rowsExamined != null && (
        <p className="read">
          <strong>{formatCount(rows.rowsExamined)}</strong>행 읽음
          {tried && <span>샌드박스에 적용한 결과입니다. 대상 DB는 바뀌지 않았습니다.</span>}
          {running && <span>샌드박스에서 측정하고 있습니다.</span>}
        </p>
      )}
    </CabinetStage>
  )
}

function Measurements({ baseline, current, verification }) {
  // MySQL이 일부 행을 세지 않은 측정이 섞이면 조회 행 수를 비교할 수 없다
  const partial = baseline.rowsPartial || current?.rowsPartial
  const rows = [
    ['기준', baseline], ['지금', current],
    ['샌드박스, 적용 전', verification?.before], ['샌드박스, 적용 후', verification?.after],
  ].filter(([, measurement]) => measurement)
  return (
    <div>
      <Table className="measured">
        <caption className="visually-hidden">측정 결과</caption>
        <TableHeader><TableRow><TableHeaderCell scope="col">측정</TableHeaderCell><TableHeaderCell scope="col" className="number">시간</TableHeaderCell><TableHeaderCell scope="col" className="number">읽은 행</TableHeaderCell></TableRow></TableHeader>
        <TableBody>
          {rows.map(([label, measurement], index) => (
            <TableRow key={label} className={index === rows.length - 1 ? 'on' : undefined}>
              <TableHeaderCell scope="row">{label}</TableHeaderCell>
              <TableCell className="number">{formatMs(measurement.execTimeMs)}</TableCell>
              <TableCell className="number">{measurement.rowsPartial ? '-' : formatCount(measurement.rowsExamined)}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
      {partial && <p className="muted">조회 행 수는 비교할 수 없습니다. MySQL이 임시 결과를 만들며 읽은 행을 세지 않습니다.</p>}
    </div>
  )
}

/** 맨 앞 수정안을 바로 검증한다. 나머지 수정안과 자세한 결과는 아래에 있다. */
function FirstFix({ fix }) {
  const verify = useAction(() => api.verify(fix.id))
  const canEdit = useCanEdit()
  const { verification } = fix
  const running = verify.isPending || isInProgress(verification)
  return (
    <section>
      <h2>추천 수정안</h2>
      <p>{suggestionTitle(fix)}</p>
      {fix.ddl && <CodeBlock label="수정 SQL" code={`${fix.ddl};`} />}
      {fix.rewrittenSql && <CodeBlock label="바꾼 쿼리" code={`${fix.rewrittenSql};`} />}
      <div className="row start">
        {canEdit && (!verification || running) && (
          <Button variant="primary" onClick={() => verify.mutate()} disabled={running} label={running ? '검증 중' : '이 수정안 검증'} />
        )}
        <a href="#fixes">{verification && !running ? '검증 결과 자세히 보기' : '근거와 다른 수정안 보기'}</a>
      </div>
      <ErrorMessage error={verify.error} />
    </section>
  )
}
