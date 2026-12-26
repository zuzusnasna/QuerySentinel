const TYPES = { INDEX: '인덱스 추가', REWRITE: '쿼리 재작성', CACHE: 'Redis 캐싱' }

export const RESULTS = {
  VERIFIED: { tone: 'ok', label: '개선 확인' },
  NO_IMPROVEMENT: { tone: 'idle', label: '개선 없음' },
  FAILED: { tone: 'fail', label: '검증 실패' },
  SKIPPED: { tone: 'warn', label: '검증 건너뜀' },
}

/** 로컬 LLM의 답은 추측이라, 샌드박스에서 개선을 확인하기 전에는 권하지 않는다. */
export const isUnproven = ({ ruleCode, verification }) => ruleCode === 'LLM' && verification?.status !== 'VERIFIED'

export function suggestionTitle({ type, ddl }) {
  return type === 'REWRITE' && ddl ? '쿼리 재작성과 인덱스 추가' : TYPES[type]
}

/** 맨 앞에서 권할 수정안. 캐시 제안, 거절되거나 밀려난 것, 확인 안 된 LLM 답은 뺀다 */
export const firstFix = (suggestions) => suggestions.find((each) => each.type !== 'CACHE' && each.guardStatus !== 'REJECTED' && !each.superseded && !isUnproven(each))
