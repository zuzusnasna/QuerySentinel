import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { api } from '../api/client.js'
import CodeBlock from '../components/CodeBlock.jsx'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import { formatCount } from '../format.js'
import { TableHeader, TableBody, TableRow, TableHeaderCell, TableCell, Table } from '@astryxdesign/core/Table'
import { Card } from '@astryxdesign/core/Card'

export default function IndexesPage() {
  const tables = useQuery({ queryKey: ['indexes'], queryFn: api.indexes })
  if (tables.isPending) return <Loading />
  if (tables.isError) return <ErrorMessage error={tables.error} onRetry={tables.refetch} />

  const redundant = tables.data.flatMap((table) => table.indexes.filter((index) => index.coveredBy).map((index) => ({ ...index, table: table.table })))

  const hidden = tables.data.flatMap((table) => table.hidden.map((index) => ({ ...index, table: table.table })))

  return (
    <>
      <section className="guide">
        <h1>{redundant.length ? `중복 인덱스 ${redundant.length}개를 정리할 수 있습니다` : '중복 인덱스가 없습니다'}</h1>
        <p>다른 인덱스의 앞부분과 같은 인덱스는 조회에 도움이 거의 없고 쓰기와 디스크 비용만 늘립니다.</p>
      </section>

      {redundant.map((index) => (
        <Card className="suggestion" padding={6} key={`${index.table}.${index.name}`}>
          <h3>{index.table}.{index.name}</h3>
          <p className="prose">
            <code>({index.columns.join(', ')})</code>는 <code>{index.coveredBy}</code>의 앞부분에 이미 들어 있습니다.
            {index.usedBy.length > 0 && ` 최근 측정에서 이 인덱스를 쓴 쿼리: ${index.usedBy.join(', ')}.`}
          </p>
          <ol className="steps">
            {index.cleanup.hideDdl && <li>
              <p>먼저 인덱스를 숨깁니다. 옵티마이저는 쓰지 않지만 데이터는 남아 있어 바로 되돌릴 수 있습니다.</p>
              <CodeBlock label="숨기는 DDL" code={`${index.cleanup.hideDdl};`} />
              <Link to={`/simulate?ddl=${encodeURIComponent(index.cleanup.hideDdl)}`}>샌드박스에서 먼저 시험하기</Link>
            </li>}
            {index.cleanup.hideDdl && <li>
              <p>며칠 지켜보며 <Link to="/">전체 다시 점검</Link>으로 느려진 쿼리가 없는지 확인합니다. 문제가 있으면 되돌립니다.</p>
              <CodeBlock label="되돌리는 DDL" code={`${index.cleanup.showDdl};`} />
            </li>}
            <li>
              <p>{index.cleanup.hideDdl ? '문제가 없으면 지웁니다.' : 'PostgreSQL에는 인덱스를 숨기는 기능이 없습니다. 샌드박스에서 먼저 시험한 뒤 지웁니다.'}</p>
              <CodeBlock label="지우는 DDL" code={`${index.cleanup.dropDdl};`} />
              {!index.cleanup.hideDdl && <Link to={`/simulate?ddl=${encodeURIComponent(index.cleanup.dropDdl)}`}>샌드박스에서 먼저 시험하기</Link>}
            </li>
          </ol>
          <p className="muted">이 도구는 대상 DB를 바꾸지 않습니다.{index.cleanup.hideDdl && ' FORCE INDEX처럼 이름을 직접 쓰는 쿼리는 숨긴 인덱스에서 오류가 납니다.'}</p>
        </Card>
      ))}

      {hidden.length > 0 && (
        <section>
          <h2>숨겨 둔 인덱스</h2>
          <p className="prose">옵티마이저가 쓰지 않지만 쓰기와 디스크 비용은 그대로 듭니다. 확인이 끝났으면 지우거나 되돌리세요.</p>
          {hidden.map((index) => (
            <article key={`${index.table}.${index.name}`} className="split">
              <CodeBlock label={`${index.name} 지우기`} code={`${index.cleanup.dropDdl};`} />
              <CodeBlock label={`${index.name} 되돌리기`} code={`${index.cleanup.showDdl};`} />
            </article>
          ))}
        </section>
      )}

      <section>
        <h2>테이블별 인덱스</h2>
        <div className="table-grid">
        {tables.data.map((table) => (
          <Table key={table.table} className="stack">
              <caption>{table.table} <span className="muted">약 {formatCount(table.estimatedRows)}행</span></caption>
              <TableHeader><TableRow><TableHeaderCell scope="col">인덱스</TableHeaderCell><TableHeaderCell scope="col">컬럼</TableHeaderCell><TableHeaderCell scope="col">쓰는 감시 쿼리</TableHeaderCell></TableRow></TableHeader>
              <TableBody>
                {table.indexes.map((index) => (
                  <TableRow key={index.name}>
                    <TableCell data-label="인덱스">{index.name}{index.unique && <span className="muted"> 유니크</span>}{index.coveredBy && <> <span className="changed">중복</span></>}</TableCell>
                    <TableCell data-label="컬럼"><code>{index.columns.join(', ')}</code></TableCell>
                    <TableCell data-label="쓰는 쿼리">{index.usedBy.join(', ') || <span className="muted">없음</span>}</TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
        ))}
        </div>
        <p className="muted">감시 중인 쿼리만 확인하므로 &lsquo;없음&rsquo;이어도 다른 쿼리가 쓰고 있을 수 있습니다.</p>
      </section>
    </>
  )
}
