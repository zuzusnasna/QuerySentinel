import { useState } from 'react'
import { formatMs, formatTime } from '../format.js'
import { STATES } from '../states.js'

const SLOTS = 30

/** 최근 점검을 칸으로 잇는다. 색은 판정, 높이는 기준보다 느려진 정도(100배에서 가득)다. */
export default function CheckStrip({ history, baselineMs }) {
  const [active, setActive] = useState(null)
  const points = history.slice(-SLOTS)
  if (points.length === 0) return <span className="muted">기록 없음</span>
  const height = ({ execTimeMs }) => {
    if (execTimeMs == null || !baselineMs) return 100
    return 30 + Math.min(Math.max(Math.log10(execTimeMs / baselineMs), 0) / 2, 1) * 70
  }
  const point = points[active]
  return (
    <span className="strip" role="img" aria-label={`최근 점검 ${points.length}회 가운데 ${points.filter(({ status }) => status !== 'OK').length}회 느려짐`}
      onPointerLeave={() => setActive(null)}>
      {Array.from({ length: SLOTS - points.length }, (_, index) => <i key={`empty ${index}`} />)}
      {points.map((each, index) => (
        <i key={index} onPointerEnter={() => setActive(index)}><b className={STATES[each.status].tone} style={{ height: `${height(each)}%` }} /></i>
      ))}
      {point && <span className="tooltip"><strong>{point.execTimeMs == null ? '실행하지 못함' : formatMs(point.execTimeMs)}</strong><span>{STATES[point.status].label}, {formatTime(point.checkedAt)}</span></span>}
    </span>
  )
}
