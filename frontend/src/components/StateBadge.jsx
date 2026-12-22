const STATES = {
  OK: { icon: '✓', label: '정상', tone: 'good' },
  WARN: { icon: '!', label: '경고', tone: 'warning' },
  FAIL: { icon: '✕', label: '실패', tone: 'critical' },
  NOT_CHECKED: { icon: '–', label: '점검 전', tone: 'neutral' },
  NO_BASELINE: { icon: '–', label: '기준 없음', tone: 'neutral' },
}

export default function StateBadge({ state }) {
  const { icon, label, tone } = STATES[state]
  return (
    <span className={`badge ${tone}`}>
      <span className="badge-icon" aria-hidden="true">{icon}</span>
      {label}
    </span>
  )
}
