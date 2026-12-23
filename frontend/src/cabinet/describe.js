/** 그림을 볼 수 없는 사람에게 읽어 줄 설명 */
export function describeCabinets(cabinets) {
  const gone = cabinets.flatMap(({ table, drawers }) => drawers.filter((each) => each.gone).map(({ name }) => `${table}의 ${name}`))
  return `테이블은 캐비닛, 인덱스는 서랍입니다. ${cabinets.map(({ table, drawers }) => `${table} ${drawers.filter((each) => !each.gone).length}개`).join(', ')}.${gone.length ? ` ${gone.join(', ')} 자리가 비어 있습니다.` : ''}`
}
