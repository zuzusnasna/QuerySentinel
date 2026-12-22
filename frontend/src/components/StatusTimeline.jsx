import { useState } from 'react'
import { formatTime } from '../format.js'
import { STATES } from '../states.js'
import { buildTimeline } from '../timeline.js'

const ORDER = ['OK', 'WARN', 'FAIL']

/** 점검할 때마다 정상, 경고, 실패가 몇 개였는지 쌓아 보여준다. */
export default function StatusTimeline({ queries }) {
  const [active, setActive] = useState(null)
  const moments = buildTimeline(queries)
  if (moments.length === 0) return null
  const most = Math.max(...moments.map(({ OK, WARN, FAIL }) => OK + WARN + FAIL))
  const shown = moments[active] ?? moments.at(-1)
  const describe = (each) => `${formatTime(each.at)}, ${ORDER.toReversed().map((key) => `${STATES[key].label} ${each[key]}`).join(', ')}`
  return (
    <figure className="timeline">
      <figcaption>
        <strong>전체 상태의 변화</strong>
        <span className="keys">{ORDER.toReversed().map((key) => <span key={key} className={`key ${STATES[key].tone}`}>{STATES[key].label} {shown[key]}</span>)}</span>
      </figcaption>
      <div className="columns" role="img" aria-label={`최근 점검 ${moments.length}번. 마지막은 ${describe(moments.at(-1))}`} onPointerLeave={() => setActive(null)}>
        {moments.map((each, index) => (
          <span key={each.at} className={index === active ? 'on' : undefined} onPointerEnter={() => setActive(index)}>
            {ORDER.map((key) => each[key] > 0 && <i key={key} className={STATES[key].tone} style={{ height: `${(each[key] / most) * 100}%` }} />)}
          </span>
        ))}
      </div>
      <p className="muted">{active == null ? '점검할 때마다 센 쿼리 수입니다. 오른쪽이 최근입니다.' : formatTime(shown.at)}</p>
    </figure>
  )
}
