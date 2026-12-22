import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { ROLES, useSession } from '../api/useSession.js'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import { Badge } from '../components/StateBadge.jsx'
import { formatTime } from '../format.js'

const EMPTY = { username: '', password: '', role: 'EDITOR' }

export default function UsersPage() {
  const users = useQuery({ queryKey: ['users'], queryFn: api.users })
  return (
    <>
      <div className="split form-split">
        <div className="block plain">
          <h1>계정</h1>
          <p>사람마다 계정을 따로 만드세요. 작업 기록에 누가 했는지 남습니다.</p>
          <dl className="roles">
            {Object.entries(ROLES).map(([key, { label, description }]) => <div key={key}><dt>{label}</dt><dd>{description}</dd></div>)}
          </dl>
        </div>
        <CreateForm />
      </div>
      {users.data && <PendingUsers users={users.data.filter((user) => user.pending)} />}
      <section>
        <h2>등록된 계정</h2>
        {users.isPending && <Loading />}
        <ErrorMessage error={users.error} onRetry={users.refetch} />
        {users.data && <UserTable users={users.data.filter((user) => !user.pending)} />}
      </section>
    </>
  )
}

function CreateForm() {
  const [form, setForm] = useState(EMPTY)
  const create = useAction(api.createUser, { onSuccess: () => setForm(EMPTY) })
  const change = (event) => setForm({ ...form, [event.target.name]: event.target.value })

  function submit(event) {
    event.preventDefault()
    create.mutate(form)
  }

  return (
    <form className="form" onSubmit={submit}>
      <label>
        아이디
        <input name="username" value={form.username} onChange={change} maxLength={50} autoComplete="off" autoCapitalize="none" spellCheck={false} required />
      </label>
      <label>
        임시 비밀번호 (12자 이상)
        <input type="password" name="password" value={form.password} onChange={change} minLength={12} autoComplete="new-password" required />
      </label>
      <label>
        권한
        <RoleSelect name="role" value={form.role} onChange={change} />
      </label>
      <div className="row start">
        <button type="submit" className="primary" disabled={create.isPending}>{create.isPending ? '만드는 중' : '계정 만들기'}</button>
        {create.isSuccess && <span role="status">{create.data.username} 계정을 만들었습니다. 처음 로그인하면 비밀번호를 바꾸게 됩니다.</span>}
      </div>
      <ErrorMessage error={create.error} />
    </form>
  )
}

function RoleSelect(props) {
  return (
    <select {...props}>
      {Object.entries(ROLES).map(([key, { label }]) => <option key={key} value={key}>{label}</option>)}
    </select>
  )
}

function PendingUsers({ users }) {
  const approve = useAction(api.changeUser)
  if (users.length === 0 && !approve.isSuccess) return null
  return (
    <section aria-labelledby="pending-users">
      <h2 id="pending-users">승인 대기 {users.length}명</h2>
      {users.length > 0 && <p className="prose">SSO로 처음 로그인한 사람입니다. 권한을 고르고 승인해야 화면을 쓸 수 있습니다.</p>}
      {approve.isSuccess && <p role="status">{approve.data.username} 계정을 승인했습니다.</p>}
      <ErrorMessage error={approve.error} />
      {users.length > 0 && (
        <div className="table-scroll">
          <table className="stack">
            <thead>
              <tr>
                <th scope="col">아이디</th>
                <th scope="col">상태</th>
                <th scope="col">처음 로그인</th>
                <th scope="col">권한</th>
                <th scope="col"><span className="visually-hidden">작업</span></th>
              </tr>
            </thead>
            <tbody>
              {users.map((user) => <PendingRow key={user.id} user={user} approve={approve} />)}
            </tbody>
          </table>
        </div>
      )}
    </section>
  )
}

function PendingRow({ user, approve }) {
  const [role, setRole] = useState(user.role)
  return (
    <tr>
      <td data-label="아이디"><strong>{user.username}</strong></td>
      <td data-label="상태"><Badge icon="!" label="승인 대기" tone="warn" /></td>
      <td data-label="처음 로그인" className="nowrap">{formatTime(user.createdAt)}</td>
      <td data-label="권한">
        <RoleSelect aria-label={`${user.username} 권한`} value={role} disabled={approve.isPending} onChange={(event) => setRole(event.target.value)} />
      </td>
      <td>
        <button type="button" className="primary" aria-label={`${user.username} 승인`} disabled={approve.isPending}
          onClick={() => approve.mutate({ id: user.id, role, active: true })}>승인</button>
      </td>
    </tr>
  )
}

function UserTable({ users }) {
  const me = useSession().data.username
  const change = useAction(api.changeUser)
  const [resetting, setResetting] = useState(null)

  function toggle(user) {
    if (user.active && !window.confirm(`'${user.username}' 계정을 중지할까요? 로그인이 바로 끊깁니다.`)) return
    change.mutate({ ...user, active: !user.active })
  }

  return (
    <>
      <ErrorMessage error={change.error} />
      <div className="table-scroll">
        <table className="stack">
          <thead>
            <tr>
              <th scope="col">아이디</th>
              <th scope="col">권한</th>
              <th scope="col">상태</th>
              <th scope="col">마지막 로그인</th>
              <th scope="col"><span className="visually-hidden">작업</span></th>
            </tr>
          </thead>
          <tbody>
            {users.map((user) => (
              <tr key={user.id}>
                <td data-label="아이디"><strong>{user.username}</strong>{user.sso && <span className="muted"> SSO</span>}</td>
                <td data-label="권한">
                  <RoleSelect aria-label={`${user.username} 권한`} value={user.role} disabled={change.isPending || user.username === me}
                    onChange={(event) => change.mutate({ ...user, role: event.target.value })} />
                </td>
                <td data-label="상태" className="nowrap">{!user.active ? '중지' : user.mustChangePassword ? '임시 비밀번호' : '사용 중'}</td>
                <td data-label="마지막 로그인" className="nowrap">{formatTime(user.lastLoginAt)}</td>
                <td>
                  {user.username !== me && (
                    <div className="actions">
                      {!user.sso && <button type="button" className="small" aria-label={`${user.username} 비밀번호 재설정`} onClick={() => setResetting(user)}>비밀번호 재설정</button>}
                      <button type="button" className="small" aria-label={`${user.username} ${user.active ? '중지' : '다시 사용'}`}
                        disabled={change.isPending} onClick={() => toggle(user)}>{user.active ? '중지' : '다시 사용'}</button>
                    </div>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {resetting && <ResetForm key={resetting.id} user={resetting} onClose={() => setResetting(null)} />}
    </>
  )
}

function ResetForm({ user, onClose }) {
  const [password, setPassword] = useState('')
  const reset = useAction(api.resetPassword, { onSuccess: onClose })

  function submit(event) {
    event.preventDefault()
    reset.mutate({ id: user.id, password })
  }

  return (
    <form className="form narrow" onSubmit={submit}>
      <label>
        {user.username}의 새 임시 비밀번호 (12자 이상)
        <input type="password" value={password} onChange={(event) => setPassword(event.target.value)} minLength={12} autoComplete="new-password" required autoFocus />
      </label>
      <div className="row start">
        <button type="submit" className="primary" disabled={reset.isPending}>재설정</button>
        <button type="button" onClick={onClose}>취소</button>
      </div>
      <ErrorMessage error={reset.error} />
    </form>
  )
}
