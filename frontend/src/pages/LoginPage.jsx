import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api } from '../api/client.js'
import { ErrorMessage } from '../components/Feedback.jsx'

export default function LoginPage({ notice }) {
  const queryClient = useQueryClient()
  const [form, setForm] = useState({ username: '', password: '' })
  const login = useMutation({
    mutationFn: async (values) => {
      await api.login(values)
      return api.session()
    },
    onSuccess: (session) => queryClient.setQueryData(['session'], session),
  })
  const change = (event) => setForm({ ...form, [event.target.name]: event.target.value })

  function submit(event) {
    event.preventDefault()
    login.mutate(form)
  }

  return (
    <main className="login">
      <h1>QuerySentinel</h1>
      {notice && <p role="status">{notice}</p>}
      <form className="form" onSubmit={submit}>
        <label>
          아이디
          <input name="username" value={form.username} onChange={change} autoComplete="username" autoCapitalize="none"
            spellCheck={false} required autoFocus />
        </label>
        <label>
          비밀번호
          <input type="password" name="password" value={form.password} onChange={change}
            autoComplete="current-password" required />
        </label>
        <button type="submit" className="primary" disabled={login.isPending}>{login.isPending ? '로그인 중' : '로그인'}</button>
        <ErrorMessage error={login.error} />
        <p className="muted">계정이 없거나 비밀번호를 잊었으면 관리자에게 요청하세요.</p>
      </form>
    </main>
  )
}
