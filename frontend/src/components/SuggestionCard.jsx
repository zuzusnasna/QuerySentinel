import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { isInProgress } from '../api/verification.js'
import { formatImprovement } from '../format.js'
import BeforeAfter from './BeforeAfter.jsx'
import CodeBlock from './CodeBlock.jsx'
import { ErrorMessage } from './Feedback.jsx'
import PlanTable from './PlanTable.jsx'

const TYPES = { INDEX: '인덱스 추가', REWRITE: '쿼리 재작성', CACHE: 'Redis 캐싱' }

const RESULTS = {
  VERIFIED: { tone: 'good', icon: '✓', label: '개선 확인' },
  NO_IMPROVEMENT: { tone: 'neutral', icon: '–', label: '개선 없음' },
  FAILED: { tone: 'critical', icon: '✕', label: '검증 실패' },
  SKIPPED: { tone: 'warning', icon: '!', label: '검증 건너뜀' },
}

export default function SuggestionCard({ suggestion }) {
  const { type, ddl, rewrittenSql, cacheGuide, verification } = suggestion
  const verify = useAction(() => api.verify(suggestion.id))
  const running = verify.isPending || isInProgress(verification)
  const rejected = suggestion.guardStatus === 'REJECTED'

  return (
    <article className="card suggestion">
      <header className="row">
        <h3>{TYPES[type]}{type === 'REWRITE' && ddl ? ' + 인덱스 추가' : ''}</h3>
        {verification && !running && <Result status={verification.status} />}
      </header>
      <p>{suggestion.rationale}</p>
      {ddl && <CodeBlock label="실행할 DDL" code={`${ddl};`} />}
      {rewrittenSql && <CodeBlock label="바꿀 쿼리" code={`${rewrittenSql};`} />}
      {cacheGuide && <CodeBlock label="적용 방법" code={cacheGuide} />}
      <p className="muted">{suggestion.expectedImprovement}</p>
      <details>
        <summary>근거로 쓴 EXPLAIN</summary>
        <PlanTable plan={suggestion.evidence} caption="수정안을 만들 때의 실행 계획" />
      </details>

      {rejected && <p className="notice critical">안전장치가 차단했습니다: {suggestion.guardReason}</p>}
      {type !== 'CACHE' && !rejected && (
        <div className="row start">
          <button type="button" className="primary" onClick={() => verify.mutate()} disabled={running}>
            {running ? '샌드박스에서 검증 중' : verification ? '다시 검증' : '샌드박스에서 검증'}
          </button>
          <span className="muted">대상 DB는 바꾸지 않고, 복제한 임시 스키마에서만 적용합니다.</span>
        </div>
      )}
      <ErrorMessage error={verify.error} />
      {verification && !running && <Verification verification={verification} />}
    </article>
  )
}

function Result({ status }) {
  const { tone, icon, label } = RESULTS[status]
  return <span className={`badge ${tone}`}><span className="badge-icon" aria-hidden="true">{icon}</span>{label}</span>
}

function Verification({ verification }) {
  const { before, after, message, resultEquivalent } = verification
  return (
    <section className="verification" aria-label="샌드박스 검증 결과">
      <h4>샌드박스 실측 결과</h4>
      {message && <p className="notice critical">{message}</p>}
      {resultEquivalent && <p className="muted">재작성한 쿼리가 원래 쿼리와 같은 행을 돌려주는 것을 확인했습니다. 행 순서는 비교하지 않습니다.</p>}
      {before && after && (
        <BeforeAfter
          before={before}
          after={after}
          beforeLabel="적용 전"
          afterLabel="적용 후"
          change={{
            time: formatImprovement(verification.timeImprovementPct),
            rows: formatImprovement(verification.rowsImprovementPct),
          }}
        />
      )}
    </section>
  )
}
