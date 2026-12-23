/** 캐비닛의 크기. 화면 높이를 정할 때 three를 불러오지 않도록 따로 둔다 */
export const ROW = 0.56
export const BASE = 0.13
export const cabinetHeight = (drawers) => BASE + drawers * ROW
