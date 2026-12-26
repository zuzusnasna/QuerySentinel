import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import CopyButton from '../components/CopyButton.jsx'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import { formatTime } from '../format.js'
import { EmptyState } from '@astryxdesign/core/EmptyState'
import { TableHeader, TableBody, TableRow, TableHeaderCell, TableCell, Table } from '@astryxdesign/core/Table'
import { TextInput } from '@astryxdesign/core/TextInput'
import Button from '../components/Button.jsx'

export default function TokensPage() {
  return (
    <>
      <div className="split form-split">
        <div className="guide">
          <h1>API 토큰</h1>
          <p>CI처럼 로그인할 수 없는 곳에서 우리 팀의 전체 점검을 실행할 때 씁니다. 점검 실행 말고는 아무것도 할 수 없고, 점검 결과에 쿼리 이름과 값이 담길 수 있습니다.</p>
        </div>
        <IssueForm />
      </div>
      <Tokens />
    </>
  )
}

function IssueForm() {
  const [name, setName] = useState('')
  const [days, setDays] = useState('90')
  const issue = useAction(api.issueToken, { onSuccess: () => setName('') })

  function submit(event) {
    event.preventDefault()
    issue.mutate({ name: name.trim(), ...(days ? { expiresInDays: Number(days) } : { neverExpires: true }) })
  }

  return (
    <form className="form" onSubmit={submit}>
      <TextInput label="이름 (어디에서 쓰는지)" value={name} onChange={setName} maxLength={30} autoComplete="off" required htmlName="name" />
      <label>
        만료
        <select value={days} onChange={(event) => setDays(event.target.value)}>
          <option value="30">30일 뒤</option>
          <option value="90">90일 뒤</option>
          <option value="365">1년 뒤</option>
          <option value="">만료 없음 (권장하지 않음)</option>
        </select>
      </label>
      <div className="row start">
        <Button type="submit" variant="primary" disabled={issue.isPending} label={issue.isPending ? '발급하는 중' : '토큰 발급'} />
      </div>
      {issue.data && (
        <div role="status">
          <p>지금만 볼 수 있습니다. 복사해 CI의 비밀 값에 넣으세요.</p>
          <p><code>{issue.data.token}</code></p>
          <CopyButton text={issue.data.token} name="토큰 복사" />
        </div>
      )}
      <ErrorMessage error={issue.error} />
    </form>
  )
}

function state({ revokedAt, expiresAt, issuerAllowed }) {
  if (revokedAt) return `${formatTime(revokedAt)} 폐기`
  if (expiresAt && new Date(expiresAt) <= new Date()) return '만료'
  return issuerAllowed ? '사용 중' : '막힘 (발급한 계정의 권한 없음)'
}

function Tokens() {
  const list = useQuery({ queryKey: ['tokens'], queryFn: api.tokens })
  const revoke = useAction(api.revokeToken)

  function confirmRevoke({ id, name }) {
    if (window.confirm(`'${name}' 토큰을 폐기할까요? 이 토큰을 쓰는 CI는 바로 실패합니다.`)) revoke.mutate(id)
  }

  return (
    <section>
      <h2>발급한 토큰</h2>
      {list.isPending && <Loading />}
      <ErrorMessage error={list.error} onRetry={list.refetch} />
      <ErrorMessage error={revoke.error} />
      {list.data?.length === 0 && <EmptyState title="발급한 토큰이 없습니다." />}
      {list.data?.length > 0 && (
          <Table className="stack">
            <TableHeader>
              <TableRow>
                <TableHeaderCell scope="col">이름</TableHeaderCell>
                <TableHeaderCell scope="col">발급한 사람</TableHeaderCell>
                <TableHeaderCell scope="col">발급</TableHeaderCell>
                <TableHeaderCell scope="col">만료</TableHeaderCell>
                <TableHeaderCell scope="col">상태</TableHeaderCell>
                <TableHeaderCell scope="col"><span className="visually-hidden">작업</span></TableHeaderCell>
              </TableRow>
            </TableHeader>
            <TableBody>
              {list.data.map((token) => (
                <TableRow key={token.id}>
                  <TableCell data-label="이름"><strong>{token.name}</strong> <span className="muted">#{token.id}</span></TableCell>
                  <TableCell data-label="발급한 사람">{token.createdBy}</TableCell>
                  <TableCell data-label="발급" className="nowrap">{formatTime(token.createdAt)}</TableCell>
                  <TableCell data-label="만료" className="nowrap">{token.expiresAt ? formatTime(token.expiresAt) : '없음'}</TableCell>
                  <TableCell data-label="상태" className="nowrap">{state(token)}</TableCell>
                  <TableCell>
                    {!token.revokedAt && (
                      <Button size="sm" variant="secondary" label={`${token.name} 폐기`} disabled={revoke.isPending}
                        onClick={() => confirmRevoke(token)}>폐기</Button>
                    )}
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
      )}
    </section>
  )
}
