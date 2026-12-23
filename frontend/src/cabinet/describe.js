/** 서랍에 마우스를 올렸을 때 읽을 말 */
export function describeDrawer({ name, columns, usedBy, gone }) {
  const readers = usedBy.length ? usedBy.join(', ') : '쓰는 감시 쿼리 없음'
  return gone ? `${name} (${columns.join(', ')}): 지금 이 인덱스가 없습니다${usedBy.length ? `. 쓰던 쿼리 ${readers}` : ''}` : `${name} (${columns.join(', ')}): ${readers}`
}

/** 그림을 볼 수 없는 사람에게 읽어 줄 설명 */
export function describeCabinets(cabinets) {
  const gone = cabinets.flatMap(({ table, drawers }) => drawers.filter((each) => each.gone).map(({ name }) => `${table}의 ${name}`))
  return `테이블은 캐비닛, 인덱스는 서랍입니다. ${cabinets.map(({ table, drawers }) => `${table} ${drawers.filter((each) => !each.gone).length}개`).join(', ')}.${gone.length ? ` ${gone.join(', ')} 자리가 비어 있습니다.` : ''}`
}
