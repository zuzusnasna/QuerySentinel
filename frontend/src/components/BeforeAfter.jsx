/** 같은 값을 전후로 나란히 놓고 길이로 견준다. 줄어든 만큼은 빗금으로 남긴다. rows: { label, before, after, format, note, noteTone } */
export default function BeforeAfter({ rows, tone, beforeLabel = '기준', afterLabel = '지금' }) {
  return (
    <div className="before-after">
      {rows.map(({ label, before, after, format, note, noteTone = tone }) => {
        const most = Math.max(before ?? 0, after ?? 0) || 1
        const percent = (value) => `${((value ?? 0) / most) * 100}%`
        return (
          <dl key={label}>
            <dt>{label}{note && <strong className={noteTone}>{note}</strong>}</dt>
            <dd><span>{beforeLabel}</span><span className="meter"><i style={{ width: percent(before) }} /></span><b>{format(before)}</b></dd>
            <dd>
              <span>{afterLabel}</span>
              <span className="meter">
                {after < before && <i className="saved" />}
                <i className={tone ?? 'now'} style={{ width: percent(after) }} />
                {after > before && <i className="was" style={{ left: percent(before) }} />}
              </span>
              <b>{format(after)}</b>
            </dd>
          </dl>
        )
      })}
    </div>
  )
}
