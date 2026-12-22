import { Link } from 'react-router'
import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { isInProgress } from '../api/verification.js'
import { formatBytes, formatCount, formatImprovement, formatMs } from '../format.js'
import BeforeAfterBars from './BeforeAfterBars.jsx'
import CodeBlock from './CodeBlock.jsx'
import { ErrorMessage } from './Feedback.jsx'
import PlanComparison from './PlanComparison.jsx'
import PlanTable from './PlanTable.jsx'
import StateBadge, { Badge } from './StateBadge.jsx'
import { RESULTS, suggestionTitle } from '../suggestions.js'

export default function SuggestionCard({ suggestion }) {
  const { type, ddl, rewrittenSql, cacheGuide, verification } = suggestion
  const verify = useAction(() => api.verify(suggestion.id))
  const running = verify.isPending || isInProgress(verification)
  const rejected = suggestion.guardStatus === 'REJECTED'

  return (
    <article className="suggestion">
      <header className="row">
        <h3>{suggestionTitle(suggestion)}</h3>
        {verification && !running && <Badge {...RESULTS[verification.status]} />}
      </header>
      <p className="prose">{suggestion.rationale}</p>
      {ddl && <CodeBlock label="실행할 DDL" code={`${ddl};`} />}
      {rewrittenSql && <CodeBlock label="바꿀 쿼리" code={`${rewrittenSql};`} />}
      {cacheGuide && <CodeBlock label="적용 방법" code={cacheGuide} sql={false} />}
      <p className="prose muted">{suggestion.expectedImprovement}</p>
      <details>
        <summary>근거로 쓴 EXPLAIN</summary>
        <PlanTable plan={suggestion.evidence} caption="수정안을 만들 때의 실행 계획" />
      </details>

      {rejected && <p className="notice fail">안전장치가 차단했습니다: {suggestion.guardReason}</p>}
      {type !== 'CACHE' && !rejected && (
        <div className="row start">
          <button type="button" className={verification ? undefined : 'primary'} onClick={() => verify.mutate()} disabled={running}>
            {running ? '샌드박스에서 검증 중' : verification ? '다시 검증' : '샌드박스에서 검증'}
          </button>
          <span className="muted">
            {running ? '데이터를 복제하고 전후를 재는 중입니다.' : '대상 DB는 바꾸지 않고, 복제한 임시 스키마에서만 적용합니다.'}
          </span>
        </div>
      )}
      {running && <div className="progress" />}
      <ErrorMessage error={verify.error} />
      {verification && !running && <Verification verification={verification} />}
    </article>
  )
}

function Verification({ verification }) {
  const { before, after, message, resultEquivalent, impacts, indexSizeBytes, status } = verification
  const labels = { beforeLabel: '적용 전', afterLabel: '적용 후' }
  return (
    <section className="verification" aria-label="샌드박스 검증 결과">
      {message && <p className="notice fail">{message}</p>}
      {before && after && (
        <>
          <div className={`block ${RESULTS[status].tone}`}>
            <h4>샌드박스 실측 결과</h4>
            <BeforeAfterBars
              before={before}
              after={after}
              {...labels}
              change={{
                time: formatImprovement(verification.timeImprovementPct),
                rows: formatImprovement(verification.rowsImprovementPct),
              }}
            />
          </div>
          <PlanComparison before={before} after={after} {...labels} />
        </>
      )}
      {resultEquivalent && <p className="muted">재작성한 쿼리가 원래 쿼리와 같은 행을 돌려주는 것을 확인했습니다. 행 순서는 비교하지 않습니다.</p>}
      {indexSizeBytes != null && <p>이 인덱스는 디스크를 약 <strong>{formatBytes(indexSizeBytes)}</strong> 더 씁니다. 쓰기 속도에 주는 영향은 재지 않았습니다.</p>}
      {impacts && <Impacts impacts={impacts} />}
    </section>
  )
}

function Impacts({ impacts }) {
  if (impacts.length === 0) return <p className="muted">같은 테이블만 쓰는 다른 감시 쿼리가 없어 영향을 비교하지 않았습니다.</p>
  return (
    <>
      <div className="table-scroll">
        <table className="stack">
          <caption>같은 테이블을 쓰는 다른 쿼리에 준 영향</caption>
          <thead>
            <tr>
              <th scope="col">쿼리</th>
              <th scope="col">판정</th>
              <th scope="col" className="number">시간</th>
              <th scope="col" className="number">조회 행</th>
            </tr>
          </thead>
          <tbody>
            {impacts.map((impact) => (
              <tr key={impact.queryId}>
                <td data-label="쿼리"><Link to={`/queries/${impact.queryId}`}>{impact.name}</Link></td>
                <td data-label="판정"><StateBadge state={impact.status} /></td>
                <td data-label="시간" className="number">{formatMs(impact.beforeMs)} → {formatMs(impact.afterMs)}</td>
                <td data-label="조회 행" className="number">{formatCount(impact.beforeRows)} → {formatCount(impact.afterRows)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <p className="muted">실행 계획과 조회 행 수가 그대로면 시간 차이는 측정 오차로 보고 정상으로 표시합니다.</p>
    </>
  )
}
