import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { api } from '../api/client.js'
import { formatCount } from '../format.js'
import { firstFix } from '../suggestions.js'
import CodeBlock from './CodeBlock.jsx'
import { ErrorMessage, Loading } from './Feedback.jsx'

/** 가장 느려진 쿼리의 SQL, 실행 계획, 수정 SQL을 대시보드에서 바로 본다. 검증은 상세 화면에서 한다. */
export default function WorstQuery({ id, name }) {
  const detail = useQuery({ queryKey: ['comparison', String(id)], queryFn: () => api.comparison(id) })
  const suggestions = useQuery({ queryKey: ['suggestions', String(id)], queryFn: () => api.suggestions(id) })
  const measured = detail.data?.current ?? detail.data?.baseline
  const fix = firstFix(suggestions.data ?? [])
  return (
    <section className="pane worst" aria-label={`가장 느려진 쿼리: ${name}`}>
      <h2>{name}</h2>
      {detail.isPending && <Loading />}
      <ErrorMessage error={detail.error} onRetry={detail.refetch} />
      {detail.data && <CodeBlock label="실행한 쿼리" code={detail.data.sql} />}
      {/* 좁은 칸에서는 표의 열이 잘리므로 테이블마다 한 덩어리로 적는다 */}
      {measured && (
        <div>
          <h3>실행 계획</h3>
          <ul className="plan-lines">
            {measured.plan.map((row, index) => (
              <li key={index}>
                <b>{row.table ?? '-'}</b> 접근 {row.accessType ?? '-'}, 인덱스 {row.key ?? '없음'}, 예상 {formatCount(row.rows)}행
                {row.extra && <span className="muted">{row.extra}</span>}
              </li>
            ))}
          </ul>
        </div>
      )}
      {fix?.ddl && <CodeBlock label="수정 SQL" code={`${fix.ddl};`} />}
      {fix?.rewrittenSql && <CodeBlock label="바꾼 쿼리" code={`${fix.rewrittenSql};`} />}
      <Link to={`/queries/${id}`}>{fix ? '검증과 다른 수정안 보기' : '원인과 수정안 만들기'}</Link>
    </section>
  )
}
