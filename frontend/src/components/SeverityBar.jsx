/** 심각도별 문제 수를 길이로 보여준다. 수는 옆의 글자가 전한다. most를 주면 여러 막대를 같은 눈금으로 견준다. */
export default function SeverityBar({ high, medium, low, most = high + medium + low }) {
  if (!most) return null
  return (
    <span className="severity-bar" aria-hidden="true">
      {[[high, 'fail'], [medium, 'warn'], [low, 'idle']].map(([count, tone]) => count > 0 && <i key={tone} className={tone} style={{ width: `${(count / most) * 100}%` }} />)}
    </span>
  )
}
