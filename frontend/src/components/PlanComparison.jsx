import AccessDiagram from './AccessDiagram.jsx'
import PlanTable from './PlanTable.jsx'

export default function PlanComparison({ before, after, beforeLabel, afterLabel }) {
  // 읽는 방식이 달라진 첫 테이블만 그린다
  const changed = after.plan.find((row) => before.plan.some((each) => each.table === row.table && each.accessType !== row.accessType))
  return (
    <>
      {changed && (
        <>
          <div className="split">
            <AccessDiagram title={beforeLabel} row={before.plan.find((each) => each.table === changed.table)} />
            <AccessDiagram title={afterLabel} row={changed} />
          </div>
          <p className="muted">{changed.table} 테이블을 읽는 방식을 나타낸 그림입니다. 칸 수는 실제 행 수의 비율이 아닙니다.</p>
        </>
      )}
      <div className="split">
        <PlanTable plan={before.plan} caption={`${beforeLabel} 실행 계획`} />
        <PlanTable plan={after.plan} compareTo={before.plan} caption={`${afterLabel} 실행 계획`} />
      </div>
      <details>
        <summary>EXPLAIN ANALYZE 원문</summary>
        <div className="split">
          <pre>{before.analyzeTree ?? '실행하지 못했습니다.'}</pre>
          <pre>{after.analyzeTree ?? '실행하지 못했습니다.'}</pre>
        </div>
      </details>
    </>
  )
}
