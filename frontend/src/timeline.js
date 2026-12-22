const MAX = 30
const WINDOW = 30

/** 점검한 시각마다 그때까지의 마지막 판정을 모아 전체 상태가 어떻게 바뀌었는지 센다. */
export function buildTimeline(queries) {
  const minute = (time) => time.slice(0, 16)
  const histories = queries.map(({ history }) => history).filter(({ length }) => length > 0)
  // 서버는 쿼리마다 최근 30회만 준다. 기록이 잘린 쿼리가 있으면 그 앞은 셀 수 없어 뺀다
  const start = histories.filter(({ length }) => length >= WINDOW).map(([first]) => minute(first.checkedAt)).toSorted().at(-1) ?? ''
  const moments = [...new Set(histories.flat().map(({ checkedAt }) => minute(checkedAt)))].filter((each) => each >= start).toSorted().slice(-MAX)
  return moments.map((at) => {
    const counts = { at, FAIL: 0, WARN: 0, OK: 0 }
    for (const history of histories) {
      const last = history.findLast(({ checkedAt }) => minute(checkedAt) <= at)
      if (last) counts[last.status] += 1
    }
    return counts
  })
}
