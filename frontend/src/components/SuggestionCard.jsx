import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { useCanEdit } from '../api/useSession.js'
import { isInProgress } from '../api/verification.js'
import { formatImprovement } from '../format.js'
import AppliedEffect from './AppliedEffect.jsx'
import CodeBlock from './CodeBlock.jsx'
import { ErrorMessage } from './Feedback.jsx'
import ImpactTable from './ImpactTable.jsx'
import PlanComparison from './PlanComparison.jsx'
import PlanTable from './PlanTable.jsx'
import ResultTable from './ResultTable.jsx'
import { Badge } from './StateBadge.jsx'
import StorageCost from './StorageCost.jsx'
import { RESULTS, isUnproven, suggestionTitle } from '../suggestions.js'
import { ProgressBar } from '@astryxdesign/core/ProgressBar'
import { Banner } from '@astryxdesign/core/Banner'
import { Card } from '@astryxdesign/core/Card'
import Button from './Button.jsx'

export default function SuggestionCard({ suggestion }) {
  const { type, ddl, rewrittenSql, cacheGuide, verification } = suggestion
  const verify = useAction(() => api.verify(suggestion.id))
  const running = verify.isPending || isInProgress(verification)
  const canEdit = useCanEdit()
  const rejected = suggestion.guardStatus === 'REJECTED'
  const usable = type !== 'CACHE' && !rejected

  return (
    <Card className="suggestion" padding={6}>
      <header className="row">
        <h3>{suggestionTitle(suggestion)}</h3>
        {verification && !running && <Badge {...RESULTS[verification.status]} />}
      </header>
      {suggestion.superseded && <p className="muted">적용 기록이 있어 남겨 둔 이전 수정안입니다. 그 뒤 다시 분석했습니다.</p>}
      {suggestion.ruleCode === 'LLM' && !rejected && (
        <p className="muted">
          로컬 LLM이 제안했습니다. {running || !isUnproven(suggestion) ? '설명은 틀릴 수 있으니 측정 결과를 보고 판단하세요.' : '샌드박스에서 개선을 확인하지 못했으니 적용하지 마세요.'}
        </p>
      )}
      <p className="prose">{suggestion.rationale}</p>
      {ddl && <CodeBlock label="실행할 DDL" code={`${ddl};`} />}
      {rewrittenSql && <CodeBlock label="바꿀 쿼리" code={`${rewrittenSql};`} />}
      {cacheGuide && <CodeBlock label="적용 방법" code={cacheGuide} sql={false} />}
      <p className="prose muted">{suggestion.expectedImprovement}</p>
      <details>
        <summary>근거로 쓴 EXPLAIN</summary>
        <PlanTable plan={suggestion.evidence} caption="수정안을 만들 때의 실행 계획" />
      </details>

      {rejected && <Banner status="error" title={`안전장치가 차단했습니다: ${suggestion.guardReason}`} />}
      {canEdit && usable && !suggestion.superseded && (
        <div className="row start">
          <Button variant={verification ? 'secondary' : 'primary'} onClick={() => verify.mutate()} disabled={running}
            label={running ? '샌드박스에서 검증 중' : verification ? '다시 검증' : '샌드박스에서 검증'} />
          <span className="muted">
            {running ? '데이터를 복제해 적용 전후를 측정하고 있습니다.' : '대상 DB는 바꾸지 않고, 복제한 임시 스키마에서만 적용합니다.'}
          </span>
        </div>
      )}
      {running && <ProgressBar className="progress" label="진행 중" isLabelHidden isIndeterminate />}
      <ErrorMessage error={verify.error} />
      {verification && !running && <Verification verification={verification} />}
      {usable && !running && !isUnproven(suggestion) && <AppliedEffect suggestion={suggestion} />}
    </Card>
  )
}

function Verification({ verification }) {
  const { before, after, message, resultEquivalent, impacts, report, status } = verification
  const labels = { beforeLabel: '적용 전', afterLabel: '적용 후' }
  return (
    <section className="verification" aria-label="샌드박스 검증 결과">
      {message && <Banner status="error" title={message} />}
      {before && after && (
        <>
          <h4>샌드박스 실측 결과</h4>
          <ResultTable caption="샌드박스 실측 결과" columns={[
            { label: '적용 전', measurement: before },
            {
              label: '적용 후', measurement: after, tone: RESULTS[status].tone,
              changes: { rows: formatImprovement(verification.rowsImprovementPct), time: formatImprovement(verification.timeImprovementPct) },
            },
          ]} />
          <PlanComparison before={before} after={after} {...labels} />
        </>
      )}
      {report && (
        <div className="split">
          <Points title="측정 결과" points={report.findings} />
          <Points title="적용 전에 확인할 점" points={report.cautions} />
        </div>
      )}
      {resultEquivalent && <p className="muted">재작성한 쿼리가 원래 쿼리와 같은 행을 돌려주는 것을 확인했습니다. 행 순서는 비교하지 않습니다.</p>}
      <StorageCost {...verification} />
      {report?.rollbackDdl && <CodeBlock label="되돌릴 때 쓸 DDL" code={`${report.rollbackDdl};`} />}
      {impacts?.length === 0 && <p className="muted">같은 테이블만 쓰는 다른 감시 쿼리가 없어 영향을 비교하지 않았습니다.</p>}
      {impacts?.length > 0 && (
        <>
          <ImpactTable impacts={impacts} caption="같은 테이블을 쓰는 다른 쿼리에 준 영향" />
          <p className="muted">실행 계획과 조회 행 수가 그대로면 시간 차이는 측정 오차로 보고 정상으로 표시합니다.</p>
        </>
      )}
    </section>
  )
}

function Points({ title, points }) {
  return (
    <div>
      <h4>{title}</h4>
      <ul className="points">{points.map((point) => <li key={point}>{point}</li>)}</ul>
    </div>
  )
}
