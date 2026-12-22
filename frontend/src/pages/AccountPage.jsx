import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api } from '../api/client.js'
import { ROLES } from '../api/useSession.js'
import { ErrorMessage } from '../components/Feedback.jsx'

const EMPTY = { current: '', next: '', again: '' }

export default function AccountPage({ session }) {
  const queryClient = useQueryClient()
  const { username, role, mustChangePassword, sso } = session
  const [form, setForm] = useState(EMPTY)
  const save = useMutation({
    mutationFn: async ({ current, next, again }) => {
      if (next !== again) throw new Error('새 비밀번호 두 개가 서로 다릅니다.')
      await api.changePassword({ current, next })
    },
    onSuccess: () => {
      queryClient.removeQueries({ predicate: ({ queryKey }) => queryKey[0] !== 'session' })
      queryClient.setQueryData(['session'], { authenticated: false, notice: '비밀번호를 바꿨습니다. 새 비밀번호로 다시 로그인하세요.' })
    },
  })
  const change = (event) => setForm({ ...form, [event.target.name]: event.target.value })

  function submit(event) {
    event.preventDefault()
    save.mutate(form)
  }

  return (
    <>
      <header className="page-head">
        <h1>{mustChangePassword ? '비밀번호를 먼저 바꾸세요' : '내 계정'}</h1>
        <p className="prose">
          {mustChangePassword ? '지금 비밀번호는 관리자가 정한 임시 비밀번호입니다. 본인만 아는 비밀번호로 바꾸면 화면을 쓸 수 있습니다.'
            : <><strong>{username}</strong> · {ROLES[role].label} 권한. {ROLES[role].description}</>}
        </p>
      </header>
      {sso ? <p className="prose">SSO로 로그인하는 계정이라 여기에는 비밀번호가 없습니다. 비밀번호는 회사 계정에서 바꾸세요.</p> : (
        <form className="form narrow" onSubmit={submit}>
          <h2>비밀번호 바꾸기</h2>
          <input type="text" name="username" value={username} autoComplete="username" readOnly hidden />
          <label>
            지금 비밀번호
            <input type="password" name="current" value={form.current} onChange={change} autoComplete="current-password" required />
          </label>
          <label>
            새 비밀번호 (12자 이상)
            <input type="password" name="next" value={form.next} onChange={change} autoComplete="new-password" minLength={12} required />
          </label>
          <label>
            새 비밀번호 확인
            <input type="password" name="again" value={form.again} onChange={change} autoComplete="new-password" required />
          </label>
          <div className="row start">
            <button type="submit" className="primary" disabled={save.isPending}>{save.isPending ? '바꾸는 중' : '비밀번호 바꾸기'}</button>
          </div>
          <p className="muted">바꾸면 다른 기기를 포함한 모든 로그인이 끝납니다.</p>
          <ErrorMessage error={save.error} />
        </form>
      )}
    </>
  )
}
