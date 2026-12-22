import { STATES } from '../states.js'

export default function StateBadge({ state }) {
  return <Badge {...STATES[state]} />
}

export function Badge({ label, tone }) {
  return <span className={`badge ${tone}`}>{label}</span>
}
