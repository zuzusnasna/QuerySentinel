const WIDTH = 96
const HEIGHT = 28

/** 최근 점검의 실행 시간 흐름. 자세한 값은 상세 화면의 추이에서 본다. */
export default function Sparkline({ history }) {
  const values = history.map((point) => point.execTimeMs).filter((value) => value != null)
  if (values.length < 2) return <span className="muted">-</span>
  const max = Math.max(...values)
  const x = (index) => 4 + (index / (values.length - 1)) * (WIDTH - 8)
  const y = (value) => HEIGHT - 4 - (value / max) * (HEIGHT - 8)
  return (
    <svg className="sparkline" width={WIDTH} height={HEIGHT} role="img" aria-label={`최근 ${values.length}회 실행 시간 추이`}>
      <polyline points={values.map((value, index) => `${x(index)},${y(value)}`).join(' ')} />
      <circle cx={x(values.length - 1)} cy={y(values.at(-1))} r="3.5" />
    </svg>
  )
}
