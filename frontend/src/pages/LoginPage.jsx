import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api } from '../api/client.js'
import { ErrorMessage } from '../components/Feedback.jsx'

export default function LoginPage() {
  const queryClient = useQueryClient()
  const [password, setPassword] = useState('')
  const login = useMutation({
    mutationFn: api.login,
    onSuccess: () => queryClient.setQueryData(['session'], { authenticated: true }),
  })

  function submit(event) {
    event.preventDefault()
    login.mutate(password)
  }

  return (
    <main className="login">
      <h1>QuerySentinel</h1>
      <form className="form" onSubmit={submit}>
        <input type="text" name="username" value="admin" autoComplete="username" readOnly hidden />
        <label>
          비밀번호
          <input type="password" name="password" value={password} onChange={(event) => setPassword(event.target.value)}
            autoComplete="current-password" required autoFocus />
        </label>
        <button type="submit" className="primary" disabled={login.isPending}>{login.isPending ? '로그인 중' : '로그인'}</button>
        <ErrorMessage error={login.error} />
        <p className="muted">서버를 띄울 때 정한 <code>QS_PASSWORD</code>입니다.</p>
      </form>
    </main>
  )
}
