import { STATES } from '../states.js'

export default function StateBadge({ state }) {
  return <Badge {...STATES[state]} />
}

export function Badge({ icon, label, tone }) {
  return (
    <span className={`badge ${tone}`}>
      <span className="badge-icon" aria-hidden="true">{icon}</span>
      {label}
    </span>
  )
}
