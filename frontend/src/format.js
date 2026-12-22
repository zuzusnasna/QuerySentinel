export function formatMs(ms) {
  if (ms == null) return '-'
  if (ms >= 1000) return `${(ms / 1000).toFixed(2)} 초`
  return `${ms.toFixed(ms < 10 ? 2 : 1)} ms`
}

export function formatCount(count) {
  return count == null ? '-' : count.toLocaleString('ko-KR')
}

export function formatRatio(ratio) {
  if (ratio == null) return '-'
  if (ratio >= 100) return `${Math.round(ratio).toLocaleString('ko-KR')}배`
  return `${ratio.toFixed(ratio < 0.1 ? 2 : 1)}배`
}

/** 줄어든 비율(%)을 "99.9% 감소"처럼 쓴다. */
export function formatImprovement(pct) {
  if (pct == null) return '-'
  if (Math.abs(pct) < 0.05) return '변화 없음'
  // 100%로 반올림하면 완전히 사라진 것처럼 보인다
  const size = pct > 0 && pct < 100 ? Math.min(Math.abs(pct), 99.9) : Math.abs(pct)
  return `${size.toFixed(1)}% ${pct > 0 ? '감소' : '증가'}`
}

export function formatTime(value) {
  if (!value) return '-'
  return new Date(value).toLocaleString('ko-KR', { dateStyle: 'short', timeStyle: 'medium' })
}

export function formatBytes(bytes) {
  if (bytes == null) return '-'
  if (Math.abs(bytes) < 1024 * 1024) return `${Math.round(bytes / 1024)} KB`
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`
}

/** 전체에서 차지하는 몫. 아주 작아도 0%로 뭉개지 않는다. */
export function formatShare(part, whole) {
  const pct = (part / whole) * 100
  if (pct > 0 && pct < 0.001) return '0.001% 미만'
  return `${Number(pct.toPrecision(pct < 1 ? 1 : 3))}%`
}
