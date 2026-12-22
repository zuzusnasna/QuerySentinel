const TYPES = { INDEX: '인덱스 추가', REWRITE: '쿼리 재작성', CACHE: 'Redis 캐싱' }

export const RESULTS = {
  VERIFIED: { tone: 'ok', label: '개선 확인' },
  NO_IMPROVEMENT: { tone: 'idle', label: '개선 없음' },
  FAILED: { tone: 'fail', label: '검증 실패' },
  SKIPPED: { tone: 'warn', label: '검증 건너뜀' },
}

export function suggestionTitle({ type, ddl }) {
  return type === 'REWRITE' && ddl ? '쿼리 재작성과 인덱스 추가' : TYPES[type]
}
