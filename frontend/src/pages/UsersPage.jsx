import { useInfiniteQuery, useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { ROLES, useSession } from '../api/useSession.js'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import { Badge } from '../components/StateBadge.jsx'
import { formatTime } from '../format.js'

const PAGE = 50
const EMPTY = { username: '', password: '', role: 'EDITOR' }

/** 아이디 순으로 50명씩 이어 부른다. */
function useUsers(filters) {
  return useInfiniteQuery({
    queryKey: ['users', filters],
    queryFn: ({ pageParam }) => api.users({ ...filters, after: pageParam }),
    initialPageParam: null,
    getNextPageParam: (last) => (last.length === PAGE ? last.at(-1).username : undefined),
  })
}

function useIsOperator() {
  return useSession().data.role === 'OPERATOR'
}

export default function UsersPage() {
  return (
    <>
      <div className="split form-split">
        <div className="guide">
          <h1>계정</h1>
          <p>사람마다 계정을 따로 만드세요. 작업 기록에 누가 했는지 남습니다.</p>
          <dl className="roles">
            {Object.entries(ROLES).map(([key, { label, description }]) => <div key={key}><dt>{label}</dt><dd>{description}</dd></div>)}
          </dl>
        </div>
        <CreateForm />
      </div>
      <PendingUsers />
      <RegisteredUsers />
    </>
  )
}

function RegisteredUsers() {
  const isOperator = useIsOperator()
  const [text, setText] = useState('')
  const [search, setSearch] = useState('')
  const [teamId, setTeamId] = useState('')
  const list = useUsers({ pending: 'false', search, teamId })
  const users = list.data?.pages.flat().filter((user) => !user.pending) ?? []

  function submit(event) {
    event.preventDefault()
    setSearch(text.trim())
  }

  return (
    <section>
      <div className="row">
        <h2>등록된 계정</h2>
        <form className="row" role="search" onSubmit={submit}>
          {isOperator && <TeamSelect aria-label="팀으로 거르기" empty="모든 팀" value={teamId} onChange={(event) => setTeamId(event.target.value)} />}
          <input type="search" aria-label="아이디로 찾기" placeholder="아이디" value={text} onChange={(event) => setText(event.target.value)} />
          <button type="submit">찾기</button>
        </form>
      </div>
      {list.isPending && <Loading />}
      <ErrorMessage error={list.error} onRetry={list.refetch} />
      {list.data && users.length === 0 && !list.hasNextPage && <p className="empty">조건에 맞는 계정이 없습니다.</p>}
      {users.length > 0 && <UserTable users={users} />}
      <MoreButton list={list}>계정 더 보기</MoreButton>
    </section>
  )
}

function MoreButton({ list, children }) {
  if (!list.hasNextPage) return null
  return (
    <div className="row start">
      <button type="button" onClick={() => list.fetchNextPage()} disabled={list.isFetchingNextPage}>{children}</button>
    </div>
  )
}

function CreateForm() {
  const session = useSession().data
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
      {session.role === 'OPERATOR' && (
        <label>
          팀
          <TeamSelect name="teamId" value={form.teamId ?? ''} empty={`내 팀 (${session.teamName})`} onChange={(event) => setForm({ ...form, teamId: Number(event.target.value) || undefined })} />
        </label>
      )}
      <div className="row start">
        <button type="submit" className="primary" disabled={create.isPending}>{create.isPending ? '만드는 중' : '계정 만들기'}</button>
        {create.isSuccess && <span role="status">{create.data.username} 계정을 만들었습니다. 처음 로그인하면 비밀번호를 바꾸게 됩니다.</span>}
      </div>
      <ErrorMessage error={create.error} />
    </form>
  )
}

/** 운영 권한은 운영 담당자만 줄 수 있다. */
function RoleSelect(props) {
  const isOperator = useIsOperator()
  return (
    <select {...props}>
      {Object.entries(ROLES).filter(([key]) => key !== 'OPERATOR' || isOperator || props.value === key).map(([key, { label }]) => <option key={key} value={key}>{label}</option>)}
    </select>
  )
}

/** empty는 팀을 고르지 않았을 때의 이름이다. 없으면 반드시 하나를 고른다. */
function TeamSelect({ empty, ...props }) {
  const teams = useQuery({ queryKey: ['teams'], queryFn: api.teams })
  return (
    <select {...props} disabled={props.disabled || !teams.data}>
      {empty && <option value="">{empty}</option>}
      {teams.data?.map(({ id, name }) => <option key={id} value={id}>{name}</option>)}
    </select>
  )
}

function PendingUsers() {
  const isOperator = useIsOperator()
  const list = useUsers({ pending: true })
  const approve = useAction(api.changeUser)
  const users = list.data?.pages.flat().filter((user) => user.pending) ?? []
  if (list.error) return <ErrorMessage error={list.error} onRetry={list.refetch} />
  if (users.length === 0 && !approve.isSuccess) return null
  return (
    <section aria-labelledby="pending-users">
      <h2 id="pending-users">승인 대기 {users.length}명{list.hasNextPage && ' 이상'}</h2>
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
                {isOperator && <th scope="col">팀</th>}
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
      <MoreButton list={list}>승인 대기 더 보기</MoreButton>
    </section>
  )
}

function PendingRow({ user, approve }) {
  const isOperator = useIsOperator()
  const [role, setRole] = useState(user.role)
  const [teamId, setTeamId] = useState(user.teamId)
  return (
    <tr>
      <td data-label="아이디"><strong>{user.username}</strong></td>
      <td data-label="상태"><Badge label="승인 대기" tone="warn" /></td>
      <td data-label="처음 로그인" className="nowrap">{formatTime(user.createdAt)}</td>
      {isOperator && (
        <td data-label="팀">
          <TeamSelect aria-label={`${user.username} 팀`} value={teamId} disabled={approve.isPending} onChange={(event) => setTeamId(Number(event.target.value))} />
        </td>
      )}
      <td data-label="권한">
        <RoleSelect aria-label={`${user.username} 권한`} value={role} disabled={approve.isPending} onChange={(event) => setRole(event.target.value)} />
      </td>
      <td>
        <button type="button" className="primary" aria-label={`${user.username} 승인`} disabled={approve.isPending}
          onClick={() => approve.mutate({ id: user.id, role, active: true, teamId: isOperator ? teamId : undefined })}>승인</button>
      </td>
    </tr>
  )
}

function UserTable({ users }) {
  const me = useSession().data.username
  const isOperator = useIsOperator()
  // 내 계정과, 관리 권한으로 본 운영 계정은 바꿀 수 없다
  const locked = (user) => user.username === me || (user.role === 'OPERATOR' && !isOperator)
  const change = useAction(api.changeUser)
  const [resetting, setResetting] = useState(null)

  function toggle(user) {
    if (user.active && !window.confirm(`'${user.username}' 계정을 중지할까요? 로그인이 바로 끊깁니다.`)) return
    change.mutate({ id: user.id, role: user.role, active: !user.active })
  }

  function move(user, event) {
    const team = event.target.selectedOptions[0].text
    if (!window.confirm(`'${user.username}' 계정을 '${team}' 팀으로 옮길까요? 지금 팀의 데이터는 더 볼 수 없습니다.`)) return
    change.mutate({ id: user.id, role: user.role, active: user.active, teamId: Number(event.target.value) })
  }

  return (
    <>
      <ErrorMessage error={change.error} />
      <div className="table-scroll">
        <table className="stack">
          <thead>
            <tr>
              <th scope="col">아이디</th>
              {isOperator && <th scope="col">팀</th>}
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
                {isOperator && (
                  <td data-label="팀">
                    <TeamSelect aria-label={`${user.username} 팀`} value={user.teamId} disabled={change.isPending || locked(user)} onChange={(event) => move(user, event)} />
                  </td>
                )}
                <td data-label="권한">
                  <RoleSelect aria-label={`${user.username} 권한`} value={user.role} disabled={change.isPending || locked(user)}
                    onChange={(event) => change.mutate({ id: user.id, role: event.target.value, active: user.active })} />
                </td>
                <td data-label="상태" className="nowrap">{!user.active ? '중지' : user.mustChangePassword ? '임시 비밀번호' : '사용 중'}</td>
                <td data-label="마지막 로그인" className="nowrap">{formatTime(user.lastLoginAt)}</td>
                <td>
                  {!locked(user) && (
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
