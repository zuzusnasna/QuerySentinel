/** 전후 두 값을 같은 눈금의 막대로 비교한다. 0에 가까워도 막대가 보이도록 최소 너비를 둔다. */
export default function Bars({ title, change, format, items }) {
  const max = Math.max(...items.map((item) => item.value), Number.EPSILON)
  return (
    <figure className="bars">
      <figcaption>
        <span>{title}</span>
        <strong>{change}</strong>
      </figcaption>
      {items.map(({ label, value }) => (
        <div className="bar-row" key={label}>
          <span className="bar-label">{label}</span>
          <span className="bar-track"><span className="bar" style={{ width: `${(value / max) * 100}%` }} /></span>
          <span className="bar-value">{format(value)}</span>
        </div>
      ))}
    </figure>
  )
}
