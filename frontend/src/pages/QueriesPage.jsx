import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router'
import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import { formatTime } from '../format.js'

export default function QueriesPage() {
  const queries = useQuery({ queryKey: ['queries'], queryFn: api.queries })
  const remove = useAction(api.remove)

  return (
    <>
      <h1>쿼리 관리</h1>
      <RegisterForm />
      <section>
        <h2>감시 중인 쿼리</h2>
        <ErrorMessage error={remove.error} />
        {queries.isPending && <Loading />}
        <ErrorMessage error={queries.error} onRetry={queries.refetch} />
        {queries.data?.length === 0 && <p className="empty">등록한 쿼리가 없습니다.</p>}
        {queries.data?.length > 0 && (
          <div className="table-scroll card">
            <table>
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
                    <td><Link to={`/queries/${query.id}`}>{query.name}</Link></td>
                    <td><code className="sql-line">{query.sql}</code></td>
                    <td className="nowrap">{formatTime(query.createdAt)}</td>
                    <td>
                      <button
                        type="button"
                        className="small"
                        aria-label={`${query.name} 삭제`}
                        disabled={remove.isPending}
                        onClick={() => window.confirm(`'${query.name}' 감시를 그만둘까요?`) && remove.mutate(query.id)}
                      >
                        삭제
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>
    </>
  )
}

function parseParams(text) {
  if (!text.trim()) return []
  let params
  try {
    params = JSON.parse(text)
  } catch {
    params = null
  }
  if (!Array.isArray(params)) throw new Error('파라미터는 JSON 배열로 쓰세요. 예: [1234, "PAID"]')
  return params
}

function RegisterForm() {
  const [form, setForm] = useState({ name: '', sql: '', params: '' })
  const register = useAction(
    async ({ name, sql, params }) => {
      const query = await api.register({ name, sql, params: parseParams(params) })
      try {
        await api.baseline(query.id)
      } catch (error) {
        throw new Error(`등록했지만 기준을 재지 못했습니다. ${error.message}`, { cause: error })
      }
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
    <form className="card form" onSubmit={submit}>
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
        파라미터 (? 순서대로, JSON 배열)
        <input name="params" value={form.params} onChange={change} spellCheck={false} placeholder="[1234]" />
      </label>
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
