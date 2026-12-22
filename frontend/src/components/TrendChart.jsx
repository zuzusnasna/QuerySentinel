import { useEffect, useRef, useState } from 'react'
import { formatCount, formatMs, formatTime } from '../format.js'
import { STATES } from '../states.js'
import StateBadge from './StateBadge.jsx'

const METRICS = {
  execTimeMs: { label: '실행 시간', format: formatMs },
  rowsExamined: { label: '조회 행 수', format: formatCount },
}
const HEIGHT = 240
const PAD = { top: 24, right: 20, bottom: 32, left: 76 }

export default function TrendChart({ history, baseline }) {
  const box = useRef(null)
  const [width, setWidth] = useState(720)
  const [metric, setMetric] = useState('execTimeMs')
  const [active, setActive] = useState(null)

  useEffect(() => {
    const observer = new ResizeObserver(([entry]) => setWidth(entry.contentRect.width))
    observer.observe(box.current)
    return () => observer.disconnect()
  }, [])

  const { format } = METRICS[metric]
  // 실행하지 못한 점검은 값이 없어 선에서 빼고 아래 표에만 남긴다
  const points = history.filter((point) => point[metric] != null)
  const max = Math.max(baseline[metric], ...points.map((point) => point[metric]), Number.EPSILON) * 1.1
  const plotWidth = width - PAD.left - PAD.right
  const x = (index) => PAD.left + (points.length === 1 ? plotWidth / 2 : (index / (points.length - 1)) * plotWidth)
  const y = (value) => PAD.top + (1 - value / max) * (HEIGHT - PAD.top - PAD.bottom)
  const hovered = points[active]

  function move(event) {
    const offset = event.clientX - event.currentTarget.getBoundingClientRect().left - PAD.left
    const index = Math.round((offset / plotWidth) * (points.length - 1))
    setActive(Math.min(Math.max(index, 0), points.length - 1))
  }

  return (
    <div className="trend">
      <div className="row">
        <div className="segmented" role="group" aria-label="추이 항목">
          {Object.entries(METRICS).map(([key, { label }]) => (
            <button key={key} type="button" aria-pressed={metric === key} onClick={() => setMetric(key)}>{label}</button>
          ))}
        </div>
        <span className="baseline-key">기준 {format(baseline[metric])}</span>
      </div>
      <div className="chart" ref={box}>
        <svg width={width} height={HEIGHT} role="img" aria-label={`최근 ${points.length}회 점검의 ${METRICS[metric].label}`}
          onPointerMove={points.length ? move : undefined} onPointerLeave={() => setActive(null)}>
          {[0, max / 2, max].map((tick) => (
            <g key={tick}>
              <line className="grid" x1={PAD.left} x2={width - PAD.right} y1={y(tick)} y2={y(tick)} />
              <text x={PAD.left - 10} y={y(tick) + 4} textAnchor="end">{format(metric === 'rowsExamined' ? Math.round(tick) : tick)}</text>
            </g>
          ))}
          <line className="baseline" x1={PAD.left} x2={width - PAD.right} y1={y(baseline[metric])} y2={y(baseline[metric])} />
          {hovered && <line className="crosshair" x1={x(active)} x2={x(active)} y1={PAD.top} y2={HEIGHT - PAD.bottom} />}
          <polyline className="line" points={points.map((point, index) => `${x(index)},${y(point[metric])}`).join(' ')} />
          {points.map((point, index) => (
            <circle key={point.checkedAt} className={`point ${STATES[point.status].tone}`} cx={x(index)} cy={y(point[metric])} r={index === active ? 7 : 5} />
          ))}
          <text x={PAD.left} y={HEIGHT - 8}>오래된 점검</text>
          <text x={width - PAD.right} y={HEIGHT - 8} textAnchor="end">최근 점검</text>
        </svg>
        {hovered && (
          <div className="tooltip" style={{ left: Math.min(Math.max(x(active), 90), width - 90) }}>
            <strong>{format(hovered[metric])}</strong>
            <span>{STATES[hovered.status].label}, {formatTime(hovered.checkedAt)}</span>
          </div>
        )}
      </div>
      <details>
        <summary>점검 기록 표로 보기</summary>
        <div className="table-scroll">
          <table>
            <thead><tr><th scope="col">상태</th><th scope="col" className="number">시간</th><th scope="col" className="number">조회 행</th><th scope="col">점검 시각</th></tr></thead>
            <tbody>
              {history.toReversed().map((point) => (
                <tr key={point.checkedAt}>
                  <td><StateBadge state={point.status} /></td>
                  <td className="number">{formatMs(point.execTimeMs)}</td>
                  <td className="number">{formatCount(point.rowsExamined)}</td>
                  <td className="nowrap">{formatTime(point.checkedAt)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </details>
    </div>
  )
}
