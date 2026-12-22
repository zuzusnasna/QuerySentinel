import { useQueryClient } from '@tanstack/react-query'
import { useEffect } from 'react'
import { NavLink, Route, Routes, Link } from 'react-router'
import { api, UNAUTHORIZED } from './api/client.js'
import { useSession } from './api/useSession.js'
import { ErrorMessage, Loading } from './components/Feedback.jsx'
import HealthBar from './components/HealthBar.jsx'
import AccountPage from './pages/AccountPage.jsx'
import AuditPage from './pages/AuditPage.jsx'
import DashboardPage from './pages/DashboardPage.jsx'
import IndexesPage from './pages/IndexesPage.jsx'
import LoginPage from './pages/LoginPage.jsx'
import QueriesPage from './pages/QueriesPage.jsx'
import QueryDetailPage from './pages/QueryDetailPage.jsx'
import SimulatePage from './pages/SimulatePage.jsx'
import UsersPage from './pages/UsersPage.jsx'

export default function App() {
  const queryClient = useQueryClient()
  const session = useSession()

  useEffect(() => {
    // 세션이 끝나면 다음 사람에게 앞의 데이터가 보이지 않게 비우고 로그인 화면으로 간다
    function signedOut() {
      queryClient.removeQueries({ predicate: ({ queryKey }) => queryKey[0] !== 'session' })
      queryClient.setQueryData(['session'], { authenticated: false })
    }
    window.addEventListener(UNAUTHORIZED, signedOut)
    return () => window.removeEventListener(UNAUTHORIZED, signedOut)
  }, [queryClient])

  if (session.isPending) return <main><Loading /></main>
  if (session.isError) return <main><ErrorMessage error={session.error} onRetry={session.refetch} /></main>
  if (!session.data.authenticated) return <LoginPage notice={session.data.notice} />

  const { username, role, mustChangePassword } = session.data

  async function logout() {
    try {
      await api.logout()
    } finally {
      window.dispatchEvent(new Event(UNAUTHORIZED))
    }
  }

  return (
    <>
      <header className="topbar">
        <Link to="/" className="brand">QuerySentinel</Link>
        {!mustChangePassword && (
          <>
            <nav aria-label="주 메뉴">
              <NavLink to="/" end>쿼리 상태</NavLink>
              <NavLink to="/queries" end>쿼리 관리</NavLink>
              <NavLink to="/indexes">인덱스 점검</NavLink>
              <NavLink to="/simulate">미리 시험하기</NavLink>
              {role === 'ADMIN' && <NavLink to="/users">계정</NavLink>}
              {role === 'ADMIN' && <NavLink to="/audit">작업 기록</NavLink>}
            </nav>
            <HealthBar />
          </>
        )}
        <div className="me">
          {mustChangePassword ? username : <Link to="/account" aria-label={`내 계정 ${username}`}>{username}</Link>}
          <button type="button" className="small" onClick={logout}>로그아웃</button>
        </div>
      </header>
      <main>
        {mustChangePassword ? <AccountPage session={session.data} /> : <Routes>
          <Route path="/" element={<DashboardPage />} />
          <Route path="/queries" element={<QueriesPage />} />
          <Route path="/queries/:id" element={<QueryDetailPage />} />
          <Route path="/indexes" element={<IndexesPage />} />
          <Route path="/simulate" element={<SimulatePage />} />
          <Route path="/account" element={<AccountPage session={session.data} />} />
          {role === 'ADMIN' && <Route path="/users" element={<UsersPage />} />}
          {role === 'ADMIN' && <Route path="/audit" element={<AuditPage />} />}
          <Route path="*" element={<p className="empty">없는 화면입니다. <Link to="/">쿼리 상태로 가기</Link></p>} />
        </Routes>}
      </main>
    </>
  )
}
