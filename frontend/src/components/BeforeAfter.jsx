import { formatCount, formatMs } from '../format.js'
import PlanTable from './PlanTable.jsx'

/** 두 측정의 시간, 행 수, 실행 계획을 나란히 보여준다. change는 시간과 행 수의 변화 문구다. */
export default function BeforeAfter({ before, after, beforeLabel, afterLabel, change }) {
  return (
    <>
      <div className="table-scroll">
        <table className="metrics">
          <thead>
            <tr>
              <th scope="col">항목</th>
              <th scope="col" className="number">{beforeLabel}</th>
              <th scope="col" className="number">{afterLabel}</th>
              <th scope="col" className="number">변화</th>
            </tr>
          </thead>
          <tbody>
            <tr>
              <th scope="row">실행 시간 (중앙값)</th>
              <td className="number">{formatMs(before.execTimeMs)}</td>
              <td className="number">{formatMs(after.execTimeMs)}</td>
              <td className="number strong">{change.time}</td>
            </tr>
            <tr>
              <th scope="row">조회 행 수</th>
              <td className="number">{formatCount(before.rowsExamined)}</td>
              <td className="number">{formatCount(after.rowsExamined)}</td>
              <td className="number strong">{change.rows}</td>
            </tr>
            <tr>
              <th scope="row">반환 행 수</th>
              <td className="number">{formatCount(before.rowsReturned)}</td>
              <td className="number">{formatCount(after.rowsReturned)}</td>
              <td className="number">-</td>
            </tr>
          </tbody>
        </table>
      </div>
      <div className="side-by-side">
        <PlanTable plan={before.plan} caption={`${beforeLabel} 실행 계획`} />
        <PlanTable plan={after.plan} compareTo={before.plan} caption={`${afterLabel} 실행 계획`} />
      </div>
      <details>
        <summary>EXPLAIN ANALYZE 원문</summary>
        <div className="side-by-side">
          <pre>{before.analyzeTree ?? '실행하지 못했습니다.'}</pre>
          <pre>{after.analyzeTree ?? '실행하지 못했습니다.'}</pre>
        </div>
      </details>
    </>
  )
}
