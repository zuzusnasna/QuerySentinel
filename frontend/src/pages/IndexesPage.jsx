import { useQuery } from '@tanstack/react-query'
import { api } from '../api/client.js'
import CodeBlock from '../components/CodeBlock.jsx'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import { formatCount } from '../format.js'

export default function IndexesPage() {
  const tables = useQuery({ queryKey: ['indexes'], queryFn: api.indexes })
  if (tables.isPending) return <Loading />
  if (tables.isError) return <ErrorMessage error={tables.error} onRetry={tables.refetch} />

  const redundant = tables.data.flatMap((table) => table.indexes.filter((index) => index.coveredBy).map((index) => ({ ...index, table: table.table })))

  return (
    <>
      <section className={`block ${redundant.length ? 'warn' : 'ok'}`}>
        <h1>{redundant.length ? `중복 인덱스 ${redundant.length}개를 정리할 수 있습니다` : '중복 인덱스가 없습니다'}</h1>
        <p>다른 인덱스의 앞부분과 같은 인덱스는 조회에 도움이 거의 없고 쓰기와 디스크 비용만 늘립니다.</p>
      </section>

      {redundant.map((index) => (
        <article className="suggestion" key={`${index.table}.${index.name}`}>
          <h3>{index.table}.{index.name}</h3>
          <p className="prose">
            <code>({index.columns.join(', ')})</code>는 <code>{index.coveredBy}</code>의 앞부분에 이미 들어 있습니다.
            {index.usedBy.length > 0 && ` 최근 측정에서 이 인덱스를 쓴 쿼리: ${index.usedBy.join(', ')}. 지운 뒤 다시 점검하세요.`}
          </p>
          <CodeBlock label="정리할 DDL" code={`${index.dropDdl};`} />
          <p className="muted">이 도구는 인덱스를 지우지 않습니다. FORCE INDEX처럼 이름을 직접 쓰는 쿼리가 있는지 확인하고 실행하세요.</p>
        </article>
      ))}

      <section>
        <h2>테이블별 인덱스</h2>
        {tables.data.map((table) => (
          <div className="table-scroll" key={table.table}>
            <table className="stack">
              <caption>{table.table} <span className="muted">약 {formatCount(table.estimatedRows)}행</span></caption>
              <thead><tr><th scope="col">인덱스</th><th scope="col">컬럼</th><th scope="col">쓰는 감시 쿼리</th></tr></thead>
              <tbody>
                {table.indexes.map((index) => (
                  <tr key={index.name}>
                    <td data-label="인덱스">{index.name}{index.unique && <span className="muted"> 유니크</span>}{index.coveredBy && <> <span className="changed">중복</span></>}</td>
                    <td data-label="컬럼"><code>{index.columns.join(', ')}</code></td>
                    <td data-label="쓰는 쿼리">{index.usedBy.join(', ') || <span className="muted">없음</span>}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        ))}
        <p className="muted">감시하지 않는 쿼리는 알 수 없습니다. &lsquo;없음&rsquo;이 쓰지 않는 인덱스라는 뜻은 아닙니다.</p>
      </section>
    </>
  )
}
