import { Link } from 'react-router'
import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { useCanEdit } from '../api/useSession.js'
import { formatCount, formatImprovement, formatMs, formatTime } from '../format.js'
import { ErrorMessage } from './Feedback.jsx'
import { TableHeader, TableBody, TableRow, TableHeaderCell, TableCell, Table } from '@astryxdesign/core/Table'
import Button from './Button.jsx'

/** 사용자가 대상 DB에 직접 적용한 수정안을 다시 재서, 예상과 나란히 보여준다. */
export default function AppliedEffect({ suggestion }) {
  const { id, type, applied } = suggestion
  const canEdit = useCanEdit()
  const measure = useAction(() => api.measureApplied(id))
  if (!canEdit && !applied) return null
  const rewrite = type === 'REWRITE'
  return (
    <section aria-label="적용 후 효과">
      <h4>적용 후 효과</h4>
      {applied && <EffectTable suggestion={suggestion} />}
      {canEdit && (
        <>
          <p className="prose muted">
            {rewrite
              ? '바꾼 쿼리를 대상 DB에서 측정해 기록합니다. 함께 제안한 인덱스가 있으면 먼저 만들어 두세요.'
              : 'DDL을 대상 DB에 직접 적용한 뒤 누르세요. 쿼리를 다시 측정해 적용 전과 비교합니다.'}
          </p>
          <div className="row start">
            <Button onClick={() => measure.mutate()} disabled={measure.isPending}
              label={measure.isPending ? '대상 DB에서 측정 중' : applied ? '효과 다시 측정' : '적용 후 효과 측정'} />
          </div>
        </>
      )}
      <ErrorMessage error={measure.error} />
      {rewrite && applied && <p className="prose">감시 중인 쿼리는 바뀌지 않습니다. 애플리케이션에 반영했다면 <Link to="/queries">바뀐 쿼리를 새로 등록</Link>하세요.</p>}
    </section>
  )
}

function EffectTable({ suggestion: { applied, predictedRows, verification } }) {
  const rows = [
    {
      label: '조회 행', before: formatCount(applied.beforeRows), after: formatCount(applied.afterRows),
      change: formatImprovement(applied.rowsImprovementPct), expected: predictedRows == null ? '-' : `약 ${formatCount(predictedRows)}`,
    },
    {
      label: '시간', before: formatMs(applied.beforeMs), after: formatMs(applied.afterMs),
      change: formatImprovement(applied.timeImprovementPct), expected: formatImprovement(verification?.timeImprovementPct),
    },
  ]
  return (
    <>
      <Table className="stack results">
          <caption className="visually-hidden">적용 전후 실측과 예상</caption>
          <TableHeader>
            <TableRow>
              <TableHeaderCell scope="col">항목</TableHeaderCell><TableHeaderCell scope="col">적용 전</TableHeaderCell><TableHeaderCell scope="col">적용 후</TableHeaderCell><TableHeaderCell scope="col">변화</TableHeaderCell><TableHeaderCell scope="col">예상</TableHeaderCell>
            </TableRow>
          </TableHeader>
          <TableBody>
            {rows.map(({ label, before, after, change, expected }) => (
              <TableRow key={label}>
                <TableHeaderCell scope="row">{label}</TableHeaderCell>
                <TableCell data-label="적용 전">{before}</TableCell>
                <TableCell data-label="적용 후">{after}</TableCell>
                <TableCell data-label="변화">{change}</TableCell>
                <TableCell data-label="예상">{expected}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      <p className="muted">{formatTime(applied.appliedAt)}에 {applied.appliedBy} 계정으로 측정했습니다. 조회 행의 예상은 수정안을 만들 때 계산한 값, 시간의 예상은 샌드박스에서 측정한 변화입니다.{applied.beforeMs == null && ' 이 수정안은 만들 때 적용 전 값을 기록하지 않아 변화를 계산할 수 없습니다.'}</p>
    </>
  )
}
