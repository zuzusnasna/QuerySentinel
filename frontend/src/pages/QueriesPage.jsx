import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import { api } from '../api/client.js'
import { registerWithBaseline } from '../api/register.js'
import { useAction } from '../api/useAction.js'
import { useCanEdit } from '../api/useSession.js'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import { formatTime } from '../format.js'

export default function QueriesPage() {
  const queries = useQuery({ queryKey: ['queries'], queryFn: api.queries })
  const remove = useAction(api.remove)
  const canEdit = useCanEdit()

  return (
    <>
      <header className="page-head">
        <h1>감시할 쿼리를 등록하고 관리합니다</h1>
        <p className="prose">등록하면 바로 기준을 측정합니다. 지금이 정상 상태일 때 등록하세요. {canEdit && <>어떤 쿼리를 등록할지 모르면 <Link to="/queries/import">슬로우 쿼리 로그에서 가져오세요</Link>.</>}</p>
      </header>
      <div className={canEdit ? 'flow' : undefined}>
      <section>
        <h2>감시 중인 쿼리</h2>
        <ErrorMessage error={remove.error} />
        {queries.isPending && <Loading />}
        <ErrorMessage error={queries.error} onRetry={queries.refetch} />
        {queries.data?.length === 0 && <p className="empty">등록한 쿼리가 없습니다.</p>}
        {queries.data?.length > 0 && (
          <div className="table-scroll">
            <table className="stack">
              <thead>
                <tr>
                  <th scope="col">이름</th>
                  <th scope="col">SQL</th>
                  <th scope="col">등록</th>
                  <th scope="col"><span className="visually-hidden">작업</span></th>
                </tr>
              </thead>
              <tbody>
                {queries.data.map((query) => (
                  <tr key={query.id}>
                    <td data-label="이름"><div><Link className="name" to={`/queries/${query.id}`}>{query.name}</Link>{query.owner && <p className="muted">담당 {query.owner}</p>}</div></td>
                    <td data-label="SQL"><div><code className="sql-line">{query.sql}</code>{query.variantCount > 1 && <p className="muted">파라미터 {query.variantCount}세트</p>}</div></td>
                    <td data-label="등록" className="nowrap">{formatTime(query.createdAt)}</td>
                    <td>
                      {canEdit && <button
                        type="button"
                        className="small"
                        aria-label={`${query.name} 삭제`}
                        disabled={remove.isPending}
                        onClick={() => window.confirm(`'${query.name}' 감시를 그만둘까요?`) && remove.mutate(query.id)}
                      >
                        삭제
                      </button>}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>
      {canEdit && (
        <aside className="flow-side form-side">
          <RegisterForm />
        </aside>
      )}
      </div>
    </>
  )
}

/** 한 줄이 파라미터 세트 하나다. */
function parseSets(text) {
  const lines = text.split('\n').filter((line) => line.trim())
  return lines.length === 0 ? [[]] : lines.map(parseParams)
}

function parseParams(text) {
  let params
  try {
    params = JSON.parse(text)
  } catch {
    params = null
  }
  if (!Array.isArray(params)) throw new Error('파라미터는 한 줄에 JSON 배열 하나로 쓰세요. 예: [1234, "PAID"]')
  return params
}

function RegisterForm() {
  // 진단 결과에서 넘어오면 찾은 쿼리를 채워 둔다
  const [search] = useSearchParams()
  const [form, setForm] = useState({ name: '', sql: search.get('sql') ?? '', params: '' })
  const register = useAction(
    async ({ name, sql, params }) => {
      const [first, ...more] = parseSets(params)
      const { query, error } = await registerWithBaseline({ name, sql, params: first, moreParams: more })
      if (error) throw error
      return query
    },
    { onSuccess: () => setForm({ name: '', sql: '', params: '' }) },
  )
  const change = (event) => setForm({ ...form, [event.target.name]: event.target.value })

  function submit(event) {
    event.preventDefault()
    register.mutate(form)
  }

  return (
    <form className="form" onSubmit={submit}>
      <h2>쿼리 등록</h2>
      <label>
        이름
        <input name="name" value={form.name} onChange={change} maxLength={100} required />
      </label>
      <label>
        SQL (SELECT 하나)
        <textarea name="sql" value={form.sql} onChange={change} rows={5} spellCheck={false} required
          placeholder="SELECT id, total_amount FROM orders WHERE user_id = ? ORDER BY created_at DESC LIMIT 20" />
      </label>
      <label>
        파라미터 (? 순서대로 JSON 배열, 한 줄에 한 세트, 최대 5줄)
        <textarea name="params" value={form.params} onChange={change} rows={2} spellCheck={false} placeholder={'[1234]\n[98765]'} />
      </label>
      <p className="muted">값에 따라 느려질 수 있으면 여러 줄로 적으세요. 모두 재고 가장 나쁜 결과로 판정합니다.</p>
      <div className="row start">
        <button type="submit" className="primary" disabled={register.isPending}>
          {register.isPending ? '등록하고 기준 측정 중' : '등록하고 기준 측정'}
        </button>
        {register.isSuccess && (
          <span role="status">등록했습니다. <Link to={`/queries/${register.data.id}`}>{register.data.name} 보기</Link></span>
        )}
      </div>
      <ErrorMessage error={register.error} />
    </form>
  )
}
