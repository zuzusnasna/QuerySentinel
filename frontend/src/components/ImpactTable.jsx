import { Link } from 'react-router'
import { formatCount, formatMs } from '../format.js'
import StateBadge from './StateBadge.jsx'

/** 샌드박스를 바꾸기 전후에 감시 쿼리가 어떻게 달라졌는지 보여준다. */
export default function ImpactTable({ impacts, caption }) {
  return (
    <div className="table-scroll">
      <table className="stack">
        <caption>{caption}</caption>
        <thead>
          <tr>
            <th scope="col">쿼리</th>
            <th scope="col">판정</th>
            <th scope="col" className="number">시간</th>
            <th scope="col" className="number">조회 행</th>
          </tr>
        </thead>
        <tbody>
          {impacts.map((impact) => (
            <tr key={impact.queryId}>
              <td data-label="쿼리">
                <div>
                  <Link className="name" to={`/queries/${impact.queryId}`}>{impact.name}</Link>
                  {impact.reasons?.map((reason) => <p key={reason} className="muted">{reason}</p>)}
                </div>
              </td>
              <td data-label="판정"><StateBadge state={impact.status} /></td>
              <td data-label="시간" className="number">{formatMs(impact.beforeMs)} → {formatMs(impact.afterMs)}</td>
              <td data-label="조회 행" className="number">{formatCount(impact.beforeRows)} → {formatCount(impact.afterRows)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}
