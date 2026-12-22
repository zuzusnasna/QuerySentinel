import { useState } from 'react'
import { Link } from 'react-router'
import { formatMs, formatRatio } from '../format.js'
import { STATES } from '../states.js'

const MAX = 6

/** 기준과 지금의 실행 시간을 한 줄에 놓는다. 0.2ms와 50ms가 함께 보이게 로그 눈금을 쓴다. */
export default function SpeedChart({ queries }) {
  const [active, setActive] = useState(null)
  const rows = queries
    .map((query) => ({ ...query, now: query.checkedAt ? query.history.at(-1)?.execTimeMs : null }))
    .filter(({ baselineMs, now }) => baselineMs > 0 && now > 0)
    .toSorted((a, b) => b.now / b.baselineMs - a.now / a.baselineMs)
    .slice(0, MAX)
  if (rows.length === 0) return null

  const values = rows.flatMap(({ baselineMs, now }) => [baselineMs, now]).map(Math.log10)
  const low = Math.floor(Math.min(...values))
  const high = Math.max(Math.ceil(Math.max(...values)), low + 1)
  const at = (ms) => `${((Math.log10(ms) - low) / (high - low)) * 100}%`
  const ticks = Array.from({ length: high - low + 1 }, (_, index) => 10 ** (low + index))
    // 폭이 좁아 다섯 개부터는 글자가 겹친다
    .filter((_, index) => high - low < 4 || index % 2 === 0)

  return (
    <figure className="speed">
      <figcaption>
        <strong>기준보다 느려진 정도</strong>
        <span className="keys"><span className="key before">기준</span><span className="key after">지금</span></span>
      </figcaption>
      <ul>
        {rows.map(({ id, name, state, baselineMs, now, timeRatio }) => (
          <li key={id} onPointerEnter={() => setActive(id)} onPointerLeave={() => setActive(null)}>
            <Link to={`/queries/${id}`} onFocus={() => setActive(id)} onBlur={() => setActive(null)}>{name}</Link>
            <span className="track">
              <span className={`span ${STATES[state].tone}`} style={{ left: `min(${at(baselineMs)}, ${at(now)})`, right: `calc(100% - max(${at(baselineMs)}, ${at(now)}))` }} />
              <span className="dot before" style={{ left: at(baselineMs) }} />
              <span className={`dot after ${STATES[state].tone}`} style={{ left: at(now) }} />
              {active === id && <span className="tooltip" role="status">{formatMs(baselineMs)} → {formatMs(now)}</span>}
            </span>
            <span className="ratio">{formatRatio(timeRatio ?? now / baselineMs)}</span>
          </li>
        ))}
        <li className="axis" aria-hidden="true">
          <span />
          <span className="track">{ticks.map((tick) => <span key={tick} style={{ left: at(tick) }}>{tick >= 1000 ? `${tick / 1000}초` : `${tick}ms`}</span>)}</span>
          <span />
        </li>
      </ul>
    </figure>
  )
}
