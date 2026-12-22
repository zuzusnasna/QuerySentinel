/** 같은 값을 전후로 나란히 놓고 길이로 견준다. rows: { label, before, after, format, note } */
export default function BeforeAfter({ rows, tone, beforeLabel = '기준', afterLabel = '지금' }) {
  return (
    <div className="before-after">
      {rows.map(({ label, before, after, format, note }) => {
        const most = Math.max(before ?? 0, after ?? 0) || 1
        const width = (value) => ({ width: `${((value ?? 0) / most) * 100}%` })
        return (
          <dl key={label}>
            <dt>{label}{note && <strong className={tone}>{note}</strong>}</dt>
            <dd><span>{beforeLabel}</span><span className="meter"><i style={width(before)} /></span><b>{format(before)}</b></dd>
            <dd><span>{afterLabel}</span><span className="meter"><i className={tone ?? 'now'} style={width(after)} /></span><b>{format(after)}</b></dd>
          </dl>
        )
      })}
    </div>
  )
}
