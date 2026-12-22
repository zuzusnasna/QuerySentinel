import { formatCount } from '../format.js'
import { AccessGlyph } from './AccessDiagram.jsx'

/** EXPLAIN 표. compareTo를 주면 같은 테이블의 값과 달라진 칸을 강조한다. */
export default function PlanTable({ plan, compareTo, caption }) {
  return (
    <div className="table-scroll">
      <table className="plan">
        <caption>{caption}</caption>
        <thead>
          <tr>
            <th scope="col">테이블</th>
            <th scope="col">접근</th>
            <th scope="col">사용 인덱스</th>
            <th scope="col" className="number">예상 행</th>
            <th scope="col">Extra</th>
          </tr>
        </thead>
        <tbody>
          {plan.map((row, index) => {
            const other = compareTo?.find((each) => each.table === row.table)
            const changed = (field) => (compareTo && other?.[field] !== row[field] ? 'changed' : undefined)
            return (
              <tr key={index}>
                <td>{row.table ?? '-'}</td>
                <td className="nowrap"><AccessGlyph type={row.accessType} /><span className={changed('accessType')}>{row.accessType ?? '-'}</span></td>
                <td><span className={changed('key')}>{row.key ?? '없음'}</span></td>
                <td className="number">{formatCount(row.rows)}</td>
                <td><span className={changed('extra')}>{row.extra ?? '-'}</span></td>
              </tr>
            )
          })}
        </tbody>
      </table>
    </div>
  )
}
