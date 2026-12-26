import { useInfiniteQuery, useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { ROLES, useSession } from '../api/useSession.js'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import { Badge } from '../components/StateBadge.jsx'
import { formatTime } from '../format.js'
import { TableHeader, TableBody, TableRow, TableHeaderCell, TableCell, Table } from '@astryxdesign/core/Table'
import { EmptyState } from '@astryxdesign/core/EmptyState'
import { TextInput } from '@astryxdesign/core/TextInput'
import Button from '../components/Button.jsx'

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
          <p>누가 작업했는지 기록에 남도록 한 사람에 하나씩 계정을 만드세요.</p>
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
          <TextInput type="search" label="아이디로 찾기" isLabelHidden placeholder="아이디" value={text} onChange={setText} />
          <Button type="submit" label="찾기" />
        </form>
      </div>
      {list.isPending && <Loading />}
      <ErrorMessage error={list.error} onRetry={list.refetch} />
      {list.data && users.length === 0 && !list.hasNextPage && <EmptyState title="조건에 맞는 계정이 없습니다." isCompact />}
      {users.length > 0 && <UserTable users={users} />}
      <MoreButton list={list}>계정 더 보기</MoreButton>
    </section>
  )
}

function MoreButton({ list, children }) {
  if (!list.hasNextPage) return null
  return (
    <div className="row start">
      <Button label={children} onClick={() => list.fetchNextPage()} disabled={list.isFetchingNextPage} />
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
      <TextInput label="아이디" htmlName="username" value={form.username} onChange={(username) => setForm({ ...form, username })}
        maxLength={50} autoComplete="off" autoCapitalize="none" spellCheck={false} required />
      <TextInput label="임시 비밀번호 (12자 이상)" type="password" htmlName="password" value={form.password} onChange={(password) => setForm({ ...form, password })}
        minLength={12} autoComplete="new-password" required />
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
        <Button type="submit" variant="primary" disabled={create.isPending} label={create.isPending ? '만드는 중' : '계정 만들기'} />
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
        <Table className="stack">
            <TableHeader>
              <TableRow>
                <TableHeaderCell scope="col">아이디</TableHeaderCell>
                <TableHeaderCell scope="col">상태</TableHeaderCell>
                <TableHeaderCell scope="col">처음 로그인</TableHeaderCell>
                {isOperator && <TableHeaderCell scope="col">팀</TableHeaderCell>}
                <TableHeaderCell scope="col">권한</TableHeaderCell>
                <TableHeaderCell scope="col"><span className="visually-hidden">작업</span></TableHeaderCell>
              </TableRow>
            </TableHeader>
            <TableBody>
              {users.map((user) => <PendingRow key={user.id} user={user} approve={approve} />)}
            </TableBody>
          </Table>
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
    <TableRow>
      <TableCell data-label="아이디"><strong>{user.username}</strong></TableCell>
      <TableCell data-label="상태"><Badge label="승인 대기" tone="warn" /></TableCell>
      <TableCell data-label="처음 로그인" className="nowrap">{formatTime(user.createdAt)}</TableCell>
      {isOperator && (
        <TableCell data-label="팀">
          <TeamSelect aria-label={`${user.username} 팀`} value={teamId} disabled={approve.isPending} onChange={(event) => setTeamId(Number(event.target.value))} />
        </TableCell>
      )}
      <TableCell data-label="권한">
        <RoleSelect aria-label={`${user.username} 권한`} value={role} disabled={approve.isPending} onChange={(event) => setRole(event.target.value)} />
      </TableCell>
      <TableCell>
        <Button variant="primary" label={`${user.username} 승인`} disabled={approve.isPending}
          onClick={() => approve.mutate({ id: user.id, role, active: true, teamId: isOperator ? teamId : undefined })}>승인</Button>
      </TableCell>
    </TableRow>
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
      <Table className="stack">
          <TableHeader>
            <TableRow>
              <TableHeaderCell scope="col">아이디</TableHeaderCell>
              {isOperator && <TableHeaderCell scope="col">팀</TableHeaderCell>}
              <TableHeaderCell scope="col">권한</TableHeaderCell>
              <TableHeaderCell scope="col">상태</TableHeaderCell>
              <TableHeaderCell scope="col">마지막 로그인</TableHeaderCell>
              <TableHeaderCell scope="col"><span className="visually-hidden">작업</span></TableHeaderCell>
            </TableRow>
          </TableHeader>
          <TableBody>
            {users.map((user) => (
              <TableRow key={user.id}>
                <TableCell data-label="아이디"><strong>{user.username}</strong>{user.sso && <span className="muted"> SSO</span>}</TableCell>
                {isOperator && (
                  <TableCell data-label="팀">
                    <TeamSelect aria-label={`${user.username} 팀`} value={user.teamId} disabled={change.isPending || locked(user)} onChange={(event) => move(user, event)} />
                  </TableCell>
                )}
                <TableCell data-label="권한">
                  <RoleSelect aria-label={`${user.username} 권한`} value={user.role} disabled={change.isPending || locked(user)}
                    onChange={(event) => change.mutate({ id: user.id, role: event.target.value, active: user.active })} />
                </TableCell>
                <TableCell data-label="상태" className="nowrap">{!user.active ? '중지' : user.mustChangePassword ? '임시 비밀번호' : '사용 중'}</TableCell>
                <TableCell data-label="마지막 로그인" className="nowrap">{formatTime(user.lastLoginAt)}</TableCell>
                <TableCell>
                  {!locked(user) && (
                    <div className="actions">
                      {!user.sso && <Button size="sm" label={`${user.username} 비밀번호 재설정`} onClick={() => setResetting(user)}>비밀번호 재설정</Button>}
                      <Button size="sm" label={`${user.username} ${user.active ? '중지' : '다시 사용'}`}
                        disabled={change.isPending} onClick={() => toggle(user)}>{user.active ? '중지' : '다시 사용'}</Button>
                    </div>
                  )}
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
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
      <TextInput label={`${user.username}의 새 임시 비밀번호 (12자 이상)`} type="password" value={password} onChange={setPassword}
        minLength={12} autoComplete="new-password" required hasAutoFocus />
      <div className="row start">
        <Button type="submit" variant="primary" disabled={reset.isPending} label="재설정" />
        <Button label="취소" onClick={onClose} />
      </div>
      <ErrorMessage error={reset.error} />
    </form>
  )
}
