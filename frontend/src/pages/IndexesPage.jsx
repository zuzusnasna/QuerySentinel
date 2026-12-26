import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router'
import { api } from '../api/client.js'
import { pollWhile } from '../api/polling.js'
import { useAction } from '../api/useAction.js'
import { useNoDatabase } from '../api/useHealth.js'
import { useCanEdit } from '../api/useSession.js'
import { isInProgress } from '../api/verification.js'
import Button from '../components/Button.jsx'
import ImpactTable from '../components/ImpactTable.jsx'
import { Banner } from '@astryxdesign/core/Banner'
import CodeBlock from '../components/CodeBlock.jsx'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import { formatCount, formatTime } from '../format.js'
import { TableHeader, TableBody, TableRow, TableHeaderCell, TableCell, Table } from '@astryxdesign/core/Table'
import { Card } from '@astryxdesign/core/Card'
import { EmptyState } from '@astryxdesign/core/EmptyState'

export default function IndexesPage() {
  const noDatabase = useNoDatabase()
  const tables = useQuery({ queryKey: ['indexes'], queryFn: api.indexes, enabled: !noDatabase })
  if (noDatabase) return <EmptyState title="연결된 DB가 없어 인덱스를 점검할 수 없습니다." headingLevel={1} />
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
          <h2>{index.table}.{index.name}</h2>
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

      <Usage />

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
        <p className="muted">이 표는 감시 중인 쿼리만 확인하므로 &lsquo;없음&rsquo;이어도 다른 쿼리가 쓰고 있을 수 있습니다.</p>
      </section>
    </>
  )
}

/** DB가 모아 둔 사용 통계로 찾은 후보. 통계를 못 읽어도 위의 중복 점검은 그대로 보인다. */
function Usage() {
  const [refetchInterval] = useState(() => pollWhile((experiments) => experiments.some(isInProgress)))
  // shortcut: 최근 시험 10건만 본다. 후보가 그보다 많아 지난 결과가 밀려나면 후보별 조회를 만든다
  const trials = useQuery({ queryKey: ['experiments', 'DDL'], queryFn: () => api.experiments('DDL'), refetchInterval })
  const usage = useQuery({ queryKey: ['index-usage'], queryFn: api.indexUsage })
  if (usage.isPending) return <Loading>사용 통계를 읽는 중입니다.</Loading>
  if (usage.isError) return <ErrorMessage error={usage.error} onRetry={usage.refetch} />
  const { unavailable, since, recent, caution, unused, merges } = usage.data

  return (
    <section>
      <h2>사용 통계로 본 인덱스</h2>
      {unavailable ? <Banner status="warning" role="status" title={unavailable} /> : (
        <>
          <aside className="notes" aria-label="사용 통계의 한계">
            <ul>
              <li>{since ? `${formatTime(since)}부터 모은 통계입니다.` : '통계를 언제부터 모았는지 알 수 없습니다.'}{recent && ' 기간이 짧거나 알 수 없어 아래 결과는 틀릴 수 있습니다.'}</li>
              <li>{caution}</li>
            </ul>
          </aside>
          {unused.length === 0 && merges.length === 0 && <EmptyState title="통계에서 쓰이지 않거나 합칠 만한 인덱스를 찾지 못했습니다." />}
          {unused.map((index) => (
            <Card className="suggestion" padding={6} key={`${index.table}.${index.name}`}>
              <h3>쓰인 기록 없음: {index.table}.{index.name}</h3>
              <p className="prose">
                <code>({index.columns.join(', ')})</code>를 읽은 기록이 없습니다.
                {index.usedBy.length > 0 && ` 다만 최근 측정에서 ${index.usedBy.join(', ')}이(가) 이 인덱스를 썼으니 지우기 전에 확인하세요.`}
              </p>
              {index.cleanup.hideDdl && <CodeBlock label={`${index.name} 숨기는 DDL`} code={`${index.cleanup.hideDdl};`} />}
              {index.cleanup.showDdl && <CodeBlock label={`${index.name} 되돌리는 DDL`} code={`${index.cleanup.showDdl};`} />}
              <CodeBlock label={`${index.name} 지우는 DDL`} code={`${index.cleanup.dropDdl};`} />
              <Link to={`/simulate?ddl=${encodeURIComponent(index.cleanup.hideDdl ?? index.cleanup.dropDdl)}`}>샌드박스에서 먼저 시험하기</Link>
            </Card>
          ))}
          <ErrorMessage error={trials.error} onRetry={trials.refetch} />
          {merges.map((merge) => <Merge key={`${merge.table}.${merge.indexes[0].name}`} merge={merge} trials={trials.data ?? []} />)}
          <p className="muted">이 도구는 위 DDL을 실행하지 않습니다.</p>
        </>
      )}
    </section>
  )
}

/** 합칠 후보 하나. 만들고 지우는 문장을 한꺼번에 샌드박스에서 재고, 느려지면 표시한다. */
function Merge({ merge, trials }) {
  const canEdit = useCanEdit()
  const start = useAction(api.tryDdl)
  const ddl = [merge.createDdl, ...merge.dropDdls].join(';\n')
  // 같은 문장을 시험한 가장 최근 것
  const trial = trials.find((each) => each.ddl === ddl)
  const running = trials.some(isInProgress)
  const worse = trial?.status === 'DONE' ? trial.impacts.filter((impact) => impact.status !== 'OK').length : 0

  return (
    <Card className="suggestion" padding={6}>
      <h3>합칠 수 있는 후보: {merge.table}.{merge.indexes.map(({ name }) => name).join(' + ')}{worse > 0 && <> <span className="changed">느려짐</span></>}</h3>
      <p className="prose">
        {merge.indexes.map(({ name, columns, reads }) => `${name}(${columns.join(', ')}) ${formatCount(reads)}회 읽음`).join(', ')}.
        {' '}<code>({merge.columns.join(', ')})</code> 하나로 바꾸면 쓰기 비용이 줄 수 있습니다. 둘째 인덱스를 쓰던 조회는 느려질 수 있으니 샌드박스에서 확인하세요.
      </p>
      <CodeBlock label="합친 인덱스를 만드는 DDL" code={`${merge.createDdl};`} />
      <CodeBlock label="확인 뒤 기존 인덱스를 지우는 DDL" code={merge.dropDdls.map((each) => `${each};`).join('\n')} />
      {trial && isInProgress(trial) && <p className="muted" role="status">샌드박스에서 재는 중입니다.</p>}
      {trial && !isInProgress(trial) && (
        <>
          {trial.status !== 'DONE' && <Banner status="warning" title={`실측하지 못했습니다. ${trial.message ?? ''}`} />}
          {trial.status === 'DONE' && (
            <>
              <Banner status={worse ? 'warning' : merge.unchecked.length ? 'info' : 'success'} title={worse ? `합치면 감시 쿼리 ${trial.impacts.length}개 가운데 ${worse}개가 느려집니다.` : `감시 쿼리 ${trial.impacts.length}개 모두 느려지지 않았습니다.`} />
              <ImpactTable impacts={trial.impacts} caption={`${formatTime(trial.finishedAt)} 실측`} />
              <p className="muted">감시 중인 쿼리만 쟀습니다. 다른 쿼리는 느려질 수 있습니다.</p>
            </>
          )}
        </>
      )}
      {merge.unchecked.length > 0 && <Banner status="warning" title={`${merge.unchecked.join(', ')}을(를) 쓰는 감시 쿼리가 없어, 실측해도 이 인덱스를 쓰던 조회는 확인되지 않습니다. 그 조회를 감시 쿼리로 등록한 뒤 다시 재세요.`} />}
      {canEdit && <Button label="샌드박스에서 실측" disabled={running || start.isPending} onClick={() => start.mutate(ddl)} />}
      <ErrorMessage error={start.error} />
    </Card>
  )
}
