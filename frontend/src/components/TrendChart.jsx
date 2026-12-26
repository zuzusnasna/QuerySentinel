import { useState } from 'react'
import { formatCount, formatMs, formatRatio, formatTime } from '../format.js'
import { buildScale, timeTicks } from '../scale.js'
import { STATES } from '../states.js'
import StateBadge from './StateBadge.jsx'
import { useWidth } from './useWidth.js'
import { TableHeader, TableBody, TableRow, TableHeaderCell, TableCell, Table } from '@astryxdesign/core/Table'
import { ToggleButton, ToggleButtonGroup } from '@astryxdesign/core/ToggleButton'

const METRICS = {
  execTimeMs: { label: '실행 시간', format: formatMs, tick: (ms) => (ms >= 1000 ? `${ms / 1000} 초` : `${ms} ms`) },
  rowsExamined: { label: '조회 행 수', format: formatCount, tick: formatCount, whole: true },
}
const HEIGHT = 280
const PAD = { top: 30, right: 86, bottom: 34, left: 88 }
const LABEL_WIDTH = 64
// 색을 구별하기 어려워도 읽히게 판정마다 모양이 다르다
const SHAPES = {
  OK: 'M-5 0a5 5 0 1 0 10 0a5 5 0 1 0-10 0z',
  WARN: 'M0-6.500 6.500 5.500h-13z',
  FAIL: 'M0-7 7 0 0 7-7 0z',
}

/** thresholds: 사용자가 정한 시간 판정 기준 { warnMs, failMs } */
export default function TrendChart({ history, baseline, thresholds }) {
  const [box, width] = useWidth(720)
  const [metric, setMetric] = useState('execTimeMs')
  const [active, setActive] = useState(null)

  const { format, tick: formatTick, label, whole } = METRICS[metric]
  // 실행하지 못한 점검은 값이 없어 선에서 빼고 아래 표에만 남긴다
  const points = history.filter((point) => point[metric] != null)
  const limits = metric !== 'execTimeMs' ? [] : [
    { tone: 'fail', label: '실패 기준', value: thresholds?.failMs }, { tone: 'warn', label: '경고 기준', value: thresholds?.warnMs },
  ].filter(({ value }) => value != null)
  const scale = buildScale([baseline[metric], ...limits.map(({ value }) => value), ...points.map((point) => point[metric])], whole)
  const plotWidth = width - PAD.left - PAD.right
  const step = points.length > 1 ? plotWidth / (points.length - 1) : plotWidth
  const x = (index) => PAD.left + (points.length === 1 ? plotWidth / 2 : index * step)
  const y = (value) => PAD.top + (1 - scale.at(value)) * (HEIGHT - PAD.top - PAD.bottom)
  const bottom = HEIGHT - PAD.bottom
  const hovered = points[active]
  const last = points.length - 1

  function move(event) {
    const offset = event.clientX - event.currentTarget.getBoundingClientRect().left - PAD.left
    setActive(Math.min(Math.max(Math.round(offset / step), 0), last))
  }

  return (
    <div className="trend">
      <div className="row">
        <ToggleButtonGroup label="추이 항목" value={metric} onChange={(key) => { if (key) { setMetric(key); setActive(null) } }}>
          {Object.entries(METRICS).map(([key, each]) => <ToggleButton key={key} value={key} label={each.label} />)}
        </ToggleButtonGroup>
        <p className="keys">
          {limits.map(({ tone, label: name, value }) => <span key={tone} className={`baseline-key ${tone}`}>{name} {format(value)}</span>)}
          <span className="baseline-key">기준 {format(baseline[metric])}</span>
        </p>
      </div>
      <div className="chart" ref={box}>
        <svg width={width} height={HEIGHT} role="img" aria-label={`최근 ${points.length}회 점검의 ${label}`}
          onPointerMove={points.length ? move : undefined} onPointerLeave={() => setActive(null)}>
          {scale.ticks.map((tick, index) => (
            <g key={tick}>
              <line className={index === 0 ? 'axis' : 'grid'} x1={PAD.left} x2={width - PAD.right} y1={y(tick)} y2={y(tick)} />
              <text x={PAD.left - 12} y={y(tick) + 5} textAnchor="end">{formatTick(tick)}</text>
            </g>
          ))}
          {points.length > 0 && timeTicks(points.map(({ checkedAt }) => checkedAt), Math.ceil(LABEL_WIDTH / step)).map(({ index, label: time }) => (
            <g key={index}>
              <line className="axis" x1={x(index)} x2={x(index)} y1={bottom} y2={bottom + 5} />
              <text x={x(index)} y={HEIGHT - 8} textAnchor="middle">{time}</text>
            </g>
          ))}
          <line className="baseline" x1={PAD.left} x2={width - PAD.right} y1={y(baseline[metric])} y2={y(baseline[metric])} />
          {limits.map(({ tone, value }) => <line key={tone} className={`limit ${tone}`} x1={PAD.left} x2={width - PAD.right} y1={y(value)} y2={y(value)} />)}
          {hovered && <line className="crosshair" x1={x(active)} x2={x(active)} y1={PAD.top} y2={bottom} />}
          <polyline className="line" points={points.map((point, index) => `${x(index)},${y(point[metric])}`).join(' ')} />
          {points.map((point, index) => (
            <path key={point.checkedAt} className={`point ${STATES[point.status].tone}`} d={SHAPES[point.status]}
              transform={`translate(${x(index)} ${y(point[metric])}) scale(${index === active ? 1.4 : 1})`} />
          ))}
          {last >= 0 && (
            <text className="latest" x={x(last) + 13} y={y(points[last][metric]) + 5}>{format(points[last][metric])}</text>
          )}
        </svg>
        {hovered && (
          <div className="tooltip" style={{ left: Math.min(Math.max(x(active), 110), width - 110) }}>
            <strong>{format(hovered[metric])}{baseline[metric] > 0 && `, 기준의 ${formatRatio(hovered[metric] / baseline[metric])}`}</strong>
            <span>{STATES[hovered.status].label}, {formatTime(hovered.checkedAt)}</span>
          </div>
        )}
      </div>
      <p className="keys">
        {[...new Set(points.map(({ status }) => status))].map((status) => (
          <span key={status} className="mark-key"><svg width="16" height="16" viewBox="-8 -8 16 16" aria-hidden="true"><path className={`point ${STATES[status].tone}`} d={SHAPES[status]} /></svg>{STATES[status].label}</span>
        ))}
        {scale.log && <span>값의 차이가 커서 세로 눈금을 {formatRatio(scale.ticks[1] / scale.ticks[0]).replace('.0', '')} 간격으로 그렸습니다.</span>}
      </p>
      <details>
        <summary>점검 기록 표로 보기</summary>
        <Table>
            <TableHeader><TableRow><TableHeaderCell scope="col">상태</TableHeaderCell><TableHeaderCell scope="col" className="number">시간</TableHeaderCell><TableHeaderCell scope="col" className="number">조회 행</TableHeaderCell><TableHeaderCell scope="col">점검 시각</TableHeaderCell></TableRow></TableHeader>
            <TableBody>
              {history.toReversed().map((point) => (
                <TableRow key={point.checkedAt}>
                  <TableCell><StateBadge state={point.status} /></TableCell>
                  <TableCell className="number">{formatMs(point.execTimeMs)}</TableCell>
                  <TableCell className="number">{formatCount(point.rowsExamined)}</TableCell>
                  <TableCell className="nowrap">{formatTime(point.checkedAt)}</TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
      </details>
    </div>
  )
}
