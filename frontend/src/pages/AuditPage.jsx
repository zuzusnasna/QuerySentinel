import { useInfiniteQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { api } from '../api/client.js'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import { formatTime } from '../format.js'

const PAGE = 50

const ACTIONS = {
  'POST /api/login': '로그인',
  'GET /api/sso/callback': 'SSO 로그인',
  'POST /api/logout': '로그아웃',
  'POST /api/account/password': '내 비밀번호 변경',
  'POST /api/users': '계정 만들기',
  'PUT /api/users/{id}': '계정 변경',
  'POST /api/users/{id}/password': '비밀번호 재설정',
  'POST /api/teams': '팀 만들기',
  'PUT /api/teams/{id}': '팀 이름 변경',
  'PUT /api/teams/{id}/connection': '팀 DB 연결',
  'PUT /api/teams/{id}/alert': '팀 알림 변경',
  'POST /api/teams/{id}/alert/test': '팀 시험 알림',
  'POST /api/tokens': 'API 토큰 발급',
  'DELETE /api/tokens/{id}': 'API 토큰 폐기',
  'PUT /api/llm': '로컬 LLM 켜기·끄기',
  'POST /api/diagnoses/database': '연결된 DB 진단',
  'POST /api/diagnoses/project': '프로젝트 진단',
  'POST /api/slow-log': '느린 쿼리 읽기',
  'POST /api/queries': '쿼리 등록',
  'DELETE /api/queries/{id}': '쿼리 삭제',
  'PUT /api/queries/{id}/settings': '판정 기준·담당자 변경',
  'PUT /api/queries/{id}/mute': '알림 끄기',
  'DELETE /api/queries/{id}/mute': '알림 다시 켜기',
  'POST /api/queries/{id}/baseline': '기준 측정',
  'POST /api/queries/{id}/check': '쿼리 점검',
  'POST /api/queries/{id}/suggestions': '수정안 만들기',
  'POST /api/checks/run': '전체 점검',
  'POST /api/suggestions/{id}/verify': '수정안 검증',
  'POST /api/suggestions/{id}/applied': '적용 효과 측정',
  'POST /api/experiments/ddl': '스키마 변경 시험',
  'POST /api/experiments/growth': '데이터 증가 시험',
  'GET /api/dataset/export': '데이터 내보내기',
}

const SSO_REASONS = { pending: '승인 대기', disabled: '중지된 계정', failed: '로그인 실패' }

function target({ action, detail }) {
  return (action === 'GET /api/sso/callback' && SSO_REASONS[detail]) || (detail ?? '-')
}

function outcome(status) {
  if (status < 400) return '성공'
  if (status === 401) return '실패'
  if (status === 403) return '권한 없음'
  return `실패 (${status})`
}

export default function AuditPage() {
  const [username, setUsername] = useState('')
  const [filter, setFilter] = useState('')
  const audit = useInfiniteQuery({
    queryKey: ['audit', filter],
    queryFn: ({ pageParam }) => api.audit({ before: pageParam, username: filter }),
    initialPageParam: null,
    getNextPageParam: (last) => (last.length === PAGE ? last.at(-1).id : undefined),
  })
  const entries = audit.data?.pages.flat() ?? []

  function submit(event) {
    event.preventDefault()
    setFilter(username.trim())
  }

  return (
    <section>
      <div className="row">
        <h1>작업 기록</h1>
        <form className="row" role="search" onSubmit={submit}>
          <input type="search" aria-label="아이디로 찾기" placeholder="아이디" value={username} onChange={(event) => setUsername(event.target.value)} />
          <button type="submit">찾기</button>
        </form>
      </div>
      <p className="prose muted">로그인과 상태를 바꾸는 모든 요청을 남깁니다. 권한이 없어 거부된 요청도 남고, 비밀번호는 남지 않습니다.</p>
      {audit.isPending && <Loading />}
      <ErrorMessage error={audit.error} onRetry={audit.refetch} />
      {audit.data && entries.length === 0 && <p className="empty">기록이 없습니다.</p>}
      {entries.length > 0 && (
        <div className="table-scroll">
          <table className="stack">
            <thead>
              <tr>
                <th scope="col">시각</th>
                <th scope="col">아이디</th>
                <th scope="col">작업</th>
                <th scope="col">대상</th>
                <th scope="col">결과</th>
                <th scope="col">접속 주소</th>
              </tr>
            </thead>
            <tbody>
              {entries.map((entry) => (
                <tr key={entry.id}>
                  <td data-label="시각" className="nowrap">{formatTime(entry.at)}</td>
                  <td data-label="아이디"><strong>{entry.username}</strong></td>
                  <td data-label="작업">{ACTIONS[entry.action] ?? entry.action}</td>
                  <td data-label="대상">{target(entry)}</td>
                  <td data-label="결과" className="nowrap">{outcome(entry.status)}</td>
                  <td data-label="접속 주소" className="nowrap">{entry.ip}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {audit.hasNextPage && (
        <div className="row start">
          <button type="button" onClick={() => audit.fetchNextPage()} disabled={audit.isFetchingNextPage}>이전 기록 더 보기</button>
        </div>
      )}
    </section>
  )
}
