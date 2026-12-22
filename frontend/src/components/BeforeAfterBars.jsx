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
      <Bars title="조회 행 수" change={change.rows} format={formatCount} items={items('rowsExamined')} />
    </div>
  )
}
