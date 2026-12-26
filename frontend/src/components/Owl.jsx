// 직접 그린 16x16 도트. 왼쪽 절반만 적고 좌우를 뒤집어 붙인다
const OWL = ['........', '.dd.....', '.dbd....', '.dbbdddd', '.dbbbbbb', null, null, null, null, null, 'ddbbbbcc', 'ddbbbccc', 'ddbbbccc', '.ddbbccc', '..ddbbbb', '....oo..']
const EYES = {
  ok: ['.dbbbbbb', '.dbwwwbb', '.dwppppw', '.dbwwwbo', '.dbbbbbo'],
  warn: ['.dbbbbbb', '.dddddbb', '.dwwppwb', '.dwwppwo', '.dbwwwbo'],
  fail: ['.dbwwwbb', '.dwwwwwb', '.dwrrwwb', '.dwrrwwo', '.dbwwwbo'],
}
const DB = ['..bbbb..', 'bwwwwwwb', 'dbbbbbbd', 'bddddddb', 'bbbbbbbb', 'bddddddb', 'bbbbbbbb', '.dddddd.']
const BODY = { ok: ['#4f9c72', '#2c5c43'], warn: ['#c9922f', '#7a561a'], fail: ['#d9604c', '#8a3324'], idle: ['#7d877f', '#465047'] }
const EYE = { w: '#f4f1e4', p: '#10140f', r: '#c4160c', o: '#f2a33c', c: '#e9dfc2' }

function rows(kind, database) {
  if (database) return DB
  let eye = 0
  return OWL.map((row) => row ?? (EYES[kind] ?? EYES.ok)[eye++]).map((row) => row + [...row].reverse().join(''))
}

/** 상태에 따라 표정과 색이 바뀌는 파수꾼 부엉이. 상태는 곁의 글자가 전하므로 장식이다. database면 DB 원통을 그린다. */
export default function Owl({ kind = 'ok', size = 24, database = false }) {
  const grid = rows(kind, database)
  const [body, dark] = BODY[kind] ?? BODY.ok
  const color = { ...EYE, b: body, d: dark }
  return (
    <svg className="owl" width={size} height={size} viewBox={`0 0 ${grid[0].length} ${grid.length}`} shapeRendering="crispEdges" aria-hidden="true">
      {grid.flatMap((row, y) => [...row].map((pixel, x) => pixel !== '.' && <rect key={`${x} ${y}`} x={x} y={y} width="1" height="1" fill={color[pixel]} />))}
    </svg>
  )
}
