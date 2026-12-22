import PlanTable from './PlanTable.jsx'

export default function PlanComparison({ before, after, beforeLabel, afterLabel }) {
  return (
    <>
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
