// 이보다 크게 벌어지면 작은 값이 바닥에 붙어 보이지 않으므로 10배 간격으로 그린다
const WIDE = 50

/** 0부터 1, 2, 5 단위로 끊은 눈금 */
export function niceTicks(max, whole = false) {
  const rough = (max || 1) / 4
  const unit = 10 ** Math.floor(Math.log10(rough))
  const step = Math.max([1, 2, 5, 10].map((each) => each * unit).find((each) => each >= rough * 0.999), whole ? 1 : 0)
  return Array.from({ length: Math.ceil((max || 1) / step - 0.001) + 1 }, (_, index) => Number((index * step).toPrecision(12)))
}

/** 값의 범위에 맞는 눈금과, 값을 0~1 높이로 바꾸는 함수 */
export function buildScale(values, whole) {
  const positive = values.filter((value) => value > 0)
  const max = Math.max(...positive, 0)
  const min = Math.min(...positive)
  if (positive.length === 0 || max / min < WIDE) {
    const ticks = niceTicks(max, whole)
    return { log: false, ticks, at: (value) => value / ticks.at(-1) }
  }
  const low = Math.floor(Math.log10(min))
  const high = Math.ceil(Math.log10(max))
  const step = Math.ceil((high - low) / 5)
  const ticks = Array.from({ length: Math.floor((high - low) / step) + 1 }, (_, index) => Number(`1e${low + index * step}`))
  return { log: true, ticks, at: (value) => (value > 0 ? Math.max((Math.log10(value) - low) / (high - low), 0) : 0) }
}

/** 날짜가 바뀌는 자리에 날짜를, 모두 같은 날이면 시각을 적는다. gap은 이름표 사이의 최소 칸 수 */
export function timeTicks(times, gap) {
  const dates = times.map((time) => new Date(time))
  const day = (date) => `${date.getMonth() + 1}. ${date.getDate()}.`
  const sameDay = dates.every((date) => date.toDateString() === dates[0].toDateString())
  const ticks = []
  dates.forEach((date, index) => {
    if (!sameDay && index > 0 && date.toDateString() === dates[index - 1].toDateString()) return
    if (ticks.length > 0 && index - ticks.at(-1).index < gap) return
    ticks.push({ index, label: sameDay ? date.toLocaleTimeString('ko-KR', { hour: '2-digit', minute: '2-digit', hour12: false }) : day(date) })
  })
  return ticks
}
