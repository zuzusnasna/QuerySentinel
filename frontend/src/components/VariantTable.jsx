import { formatCount, formatMs } from '../format.js'
import StateBadge from './StateBadge.jsx'

/** 파라미터 세트별 점검 결과. 세트가 하나면 위의 비교와 같으므로 보이지 않는다. */
export default function VariantTable({ variants }) {
  if (!variants || variants.length < 2) return null
  return (
    <section>
      <h2>파라미터별 결과</h2>
      <div className="table-scroll">
        <table className="stack">
          <thead>
            <tr>
              <th scope="col">파라미터</th>
              <th scope="col">판정</th>
              <th scope="col" className="number">시간</th>
              <th scope="col" className="number">조회 행</th>
            </tr>
          </thead>
          <tbody>
            {variants.map((each) => (
              <tr key={each.variant}>
                <td data-label="파라미터"><code>{JSON.stringify(each.params)}</code></td>
                <td data-label="판정"><StateBadge state={each.status} /></td>
                <td data-label="시간" className="number">{formatMs(each.baselineMs)} → {formatMs(each.currentMs)}</td>
                <td data-label="조회 행" className="number">{formatCount(each.baselineRows)} → {formatCount(each.currentRows)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <p className="muted">가장 나쁜 결과로 판정하고, 위의 비교도 그 파라미터로 보여줍니다.</p>
    </section>
  )
}
