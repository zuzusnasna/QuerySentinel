// 여러 사람의 화면이 같은 순간에 묻지 않게 화면마다 간격을 ±20% 다르게 한다.
// 부를 때마다 값이 달라지면 React Query가 타이머를 다시 시작하므로 한 번만 정한다
const SPREAD = 0.8 + Math.random() * 0.4

export const spread = (ms) => Math.round(ms * SPREAD)

/** 진행 중일 때만 되묻는 refetchInterval. 오래 걸리는 작업과 오류에는 간격을 늘린다. 숨은 탭에서는 React Query가 멈춘다. */
export function pollWhile(inProgress) {
  let since = null
  return ({ state }) => {
    if (!state.data || !inProgress(state.data)) {
      since = null
      return false
    }
    since ??= Date.now()
    const elapsed = Date.now() - since
    if (state.error || elapsed >= 60_000) return spread(5000)
    return spread(elapsed >= 10_000 ? 2000 : 1000)
  }
}
