import { formatCount, formatMs } from '../format.js'
import Bars from './Bars.jsx'

export default function BeforeAfterBars({ before, after, beforeLabel, afterLabel, change }) {
  const items = (field) => [
    { label: beforeLabel, value: before[field] },
    { label: afterLabel, value: after[field] },
  ]
  return (
    <div className="bars-pair">
      <Bars title="실행 시간" change={change.time} format={formatMs} items={items('execTimeMs')} />
      {before.rowsPartial || after.rowsPartial
        ? <p>조회 행 수는 비교할 수 없습니다. MySQL이 임시 결과를 만들며 읽은 행을 세지 않습니다.</p>
        : <Bars title="조회 행 수" change={change.rows} format={formatCount} items={items('rowsExamined')} />}
    </div>
  )
}
