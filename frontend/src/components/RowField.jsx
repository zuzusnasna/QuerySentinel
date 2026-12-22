import { formatCount, formatShare } from '../format.js'

const CELLS = 240

/** 읽은 행을 칸으로 나누고, 그 가운데 결과로 돌려준 만큼만 다른 색으로 칠한다. 읽고 버린 양이 한눈에 보인다. */
export default function RowField({ read, returned }) {
  const cells = Math.min(Math.max(Math.round(read), 1), CELLS)
  const used = Math.min((returned ?? 0) / read, 1) * cells
  const full = Math.floor(used + 1e-9)
  const perCell = read / cells
  return (
    <div className="row-field">
      <div className="cells" aria-hidden="true">
        {Array.from({ length: cells }, (_, index) => (
          <i key={index} className={index < full ? 'used' : undefined}>
            {/* 한 칸이 안 되는 몫은 칸 안에 넓이만큼 그린다. 너무 작으면 보이는 크기까지만 줄인다 */}
            {index === full && used > full && <b style={{ width: `${Math.max(Math.sqrt(used - full) * 100, 34)}%` }} />}
          </i>
        ))}
      </div>
      <p className="keys">
        {returned != null && <span className="key used">돌려준 행 {formatShare(Math.min(returned, read), read)}</span>}
        <span className="key">{returned == null ? '읽는 행' : '읽고 버린 행'}</span>
        {perCell > 1.5 && <span>칸 하나는 약 {formatCount(Math.round(perCell))}행</span>}
      </p>
    </div>
  )
}
