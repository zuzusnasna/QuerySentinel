import { formatCount } from '../format.js'

const CELLS = 240

/** 읽은 행을 칸으로 나누고, 그 가운데 결과로 돌려준 만큼만 다른 색으로 칠한다. 읽고 버린 양이 한눈에 보인다. */
export default function RowField({ read, returned }) {
  const cells = Math.min(Math.max(Math.round(read), 1), CELLS)
  const used = returned == null ? 0 : returned === 0 ? 0 : Math.min(Math.max(Math.round((returned / read) * cells), 1), cells)
  const perCell = read / cells
  return (
    <div className="row-field">
      <div className="cells" aria-hidden="true">
        {Array.from({ length: cells }, (_, index) => <i key={index} className={index < used ? 'used' : undefined} />)}
      </div>
      <p className="keys">
        {returned != null && <span className="key used">돌려준 행</span>}
        <span className="key">{returned == null ? '읽는 행' : '읽고 버린 행'}</span>
        {perCell > 1.5 && <span>칸 하나는 약 {formatCount(Math.round(perCell))}행</span>}
      </p>
    </div>
  )
}
