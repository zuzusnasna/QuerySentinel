// 접근 방식마다 인덱스와 테이블에서 읽는 범위. leaves는 12칸 가운데 [시작, 끝)
const ACCESS = {
  ALL: { label: '테이블 전체를 읽습니다', leaves: [0, 0], table: true, tone: 'fail' },
  index: { label: '인덱스 전체를 차례로 읽습니다', leaves: [0, 12], tone: 'warn' },
  range: { label: '인덱스의 필요한 범위만 읽습니다', leaves: [4, 8], tone: 'now' },
  ref: { label: '인덱스에서 값이 같은 행만 찾습니다', leaves: [5, 7], tone: 'now' },
  eq_ref: { label: '키로 한 행씩 찾습니다', leaves: [5, 6], tone: 'now' },
  const: { label: '키로 한 행만 찾습니다', leaves: [5, 6], tone: 'now' },
}
const CELLS = Array.from({ length: 12 }, (_, index) => index)
const BRANCHES = [0, 1, 2]

/** 표의 접근 칸에 붙는 작은 그림. 칠한 칸이 많을수록 많이 읽는 방식이다. */
export function AccessGlyph({ type }) {
  const access = ACCESS[type]
  if (!access) return null
  const [from, to] = access.table ? [0, 12] : access.leaves
  return (
    <svg className="access-glyph" width="36" height="14" viewBox="0 0 36 14" aria-hidden="true">
      {CELLS.map((index) => <rect key={index} className={index >= from && index < to ? `fill ${access.tone}` : 'cell'} x={index * 3} y="0" width="2" height="14" />)}
    </svg>
  )
}

/** 인덱스를 타고 내려가는지, 처음부터 끝까지 읽는지를 그린다. */
export default function AccessDiagram({ title, row }) {
  const access = ACCESS[row.accessType]
  if (!access) return null
  const { label, leaves: [from, to], table, tone } = access
  const inside = (index) => index >= from && index < to
  // 값을 찾아 내려가는 방식만 뿌리에서 가지를 거친다
  const seeks = !table && to - from < CELLS.length
  return (
    <figure className="access">
      <figcaption><strong>{title}</strong><span>{label}</span></figcaption>
      <svg viewBox="0 0 332 150" role="img" aria-label={`${title}: ${row.table} ${label}`}>
        <text x="0" y="22">인덱스</text>
        <text x="0" y="137">테이블</text>
        <g className={table ? 'unused' : undefined}>
          {BRANCHES.map((branch) => <path key={branch} className={seeks && branch === 1 ? `path ${tone}` : 'path'} d={`M192 24C192 38 ${106 + branch * 86} 34 ${106 + branch * 86} 48`} />)}
          {CELLS.map((index) => <path key={index} className={seeks && inside(index) ? `path ${tone}` : 'path'} d={`M${106 + Math.floor(index / 4) * 86} 60V68L${71 + index * 22} 80`} />)}
          <rect className={seeks ? `fill ${tone}` : 'cell'} x="172" y="10" width="40" height="14" rx="3" />
          {BRANCHES.map((branch) => <rect key={branch} className={seeks && branch === 1 ? `fill ${tone}` : 'cell'} x={86 + branch * 86} y="47" width="40" height="13" rx="3" />)}
          {CELLS.map((index) => <rect key={index} className={inside(index) ? `fill ${tone}` : 'cell'} x={62 + index * 22} y="80" width="18" height="14" rx="3" />)}
        </g>
        {CELLS.map((index) => <rect key={index} className={table ? `fill ${tone}` : 'cell'} x={62 + index * 22} y="124" width="18" height="18" rx="3" />)}
        {!seeks && <path className={`sweep ${tone}`} d={table ? 'M64 113H320M314 108l6 5-6 5' : 'M64 105H320M314 100l6 5-6 5'} />}
      </svg>
    </figure>
  )
}
