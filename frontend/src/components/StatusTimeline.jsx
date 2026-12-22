import { useState } from 'react'
import { formatTime } from '../format.js'
import { niceTicks, timeTicks } from '../scale.js'
import { STATES } from '../states.js'
import { buildTimeline } from '../timeline.js'
import { useWidth } from './useWidth.js'

const ORDER = ['OK', 'WARN', 'FAIL']
const HEIGHT = 224
const PAD = { top: 10, right: 12, bottom: 28, left: 34 }
const LABEL_WIDTH = 58

/** 점검할 때마다 정상, 경고, 실패가 몇 개였는지 쌓아 보여준다. */
export default function StatusTimeline({ queries }) {
  const moments = buildTimeline(queries)
  return moments.length === 0 ? null : <Timeline moments={moments} />
}

function Timeline({ moments }) {
  const [box, width] = useWidth(560)
  const [active, setActive] = useState(null)
  const most = Math.max(...moments.map(({ OK, WARN, FAIL }) => OK + WARN + FAIL))
  const ticks = niceTicks(most, true).filter((tick) => tick <= most)
  const plotHeight = HEIGHT - PAD.top - PAD.bottom
  const y = (count) => PAD.top + (1 - count / most) * plotHeight
  const slot = (width - PAD.left - PAD.right) / moments.length
  const bar = Math.min(slot - 3, 40)
  const middle = (index) => PAD.left + slot * (index + 0.5)
  const hovered = moments[active]
  const latest = moments.at(-1)
  const describe = (each) => ORDER.toReversed().map((key) => `${STATES[key].label} ${each[key]}`).join(', ')

  return (
    <figure className="timeline">
      <figcaption>
        <strong>전체 상태의 변화</strong>
        <span className="keys">{ORDER.toReversed().map((key) => <span key={key} className={`key ${STATES[key].tone}`}>{STATES[key].label} {latest[key]}</span>)}</span>
      </figcaption>
      <div className="chart" ref={box}>
        <svg width={width} height={HEIGHT} role="img" aria-label={`최근 점검 ${moments.length}번. 마지막은 ${formatTime(latest.at)}, ${describe(latest)}`}
          onPointerLeave={() => setActive(null)}>
          {ticks.map((tick) => (
            <g key={tick}>
              <line className={tick === 0 ? 'axis' : 'grid'} x1={PAD.left} x2={width - PAD.right} y1={y(tick)} y2={y(tick)} />
              <text x={PAD.left - 8} y={y(tick) + 5} textAnchor="end">{tick}</text>
            </g>
          ))}
          {moments.map((each, index) => (
            <g key={each.at} className={hovered && index !== active ? 'dim' : undefined}><Stack counts={each} x={middle(index) - bar / 2} width={bar} y={y} /></g>
          ))}
          {timeTicks(moments.map(({ at }) => at), Math.ceil(LABEL_WIDTH / slot)).map(({ index, label }) => (
            <g key={index}>
              <line className="axis" x1={middle(index)} x2={middle(index)} y1={y(0)} y2={y(0) + 5} />
              <text x={middle(index)} y={HEIGHT - 5} textAnchor="middle">{label}</text>
            </g>
          ))}
          {/* 막대가 가늘어도 고르기 쉽게 칸 전체에서 반응한다 */}
          {moments.map((each, index) => <rect key={each.at} className="hit" x={middle(index) - slot / 2} y={0} width={slot} height={HEIGHT} onPointerEnter={() => setActive(index)} />)}
        </svg>
        {hovered && (
          <div className="tooltip below" style={{ left: Math.min(Math.max(middle(active), 110), width - 110) }}>
            <strong>{describe(hovered)}</strong>
            <span>{formatTime(hovered.at)}</span>
          </div>
        )}
      </div>
      <p className="muted">점검할 때마다 센 쿼리 수입니다. 오른쪽이 최근입니다.</p>
    </figure>
  )
}

function Stack({ counts, x, width, y }) {
  const keys = ORDER.filter((key) => counts[key] > 0)
  return keys.map((key, index) => {
    const below = keys.slice(0, index).reduce((sum, each) => sum + counts[each], 0)
    const top = y(below + counts[key])
    const height = Math.max(y(below) - top - (index > 0 ? 2 : 0), 1)
    const radius = index === keys.length - 1 ? Math.min(3, height, width / 2) : 0
    // 맨 위 칸만 위쪽 모서리를 둥글게 한다
    return (
      <path key={key} className={`fill ${STATES[key].tone}`}
        d={`M${x} ${top + height}V${top + radius}q0 ${-radius} ${radius} ${-radius}H${x + width - radius}q${radius} 0 ${radius} ${radius}V${top + height}z`} />
    )
  })
}
