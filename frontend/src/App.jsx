import { useQueryClient } from '@tanstack/react-query'
import { lazy, Suspense, useEffect } from 'react'
import { NavLink, Route, Routes, Link, useLocation } from 'react-router'
import { api } from './api/client.js'
import { useSignOutStore } from './api/signOutStore.js'
import { isManager, useSession } from './api/useSession.js'
import { ErrorMessage, Loading } from './components/Feedback.jsx'
import HealthBar, { ConnectionNotice } from './components/HealthBar.jsx'
import Icon from './components/Icon.jsx'
import ThemeSwitch from './components/ThemeSwitch.jsx'
import PageBoundary from './components/PageBoundary.jsx'
import LoginPage from './pages/LoginPage.jsx'

const AccountPage = lazy(() => import('./pages/AccountPage.jsx'))
const AuditPage = lazy(() => import('./pages/AuditPage.jsx'))
const DashboardPage = lazy(() => import('./pages/DashboardPage.jsx'))
const DiagnosePage = lazy(() => import('./pages/DiagnosePage.jsx'))
const DiagnosisPage = lazy(() => import('./pages/DiagnosisPage.jsx'))
const IndexesPage = lazy(() => import('./pages/IndexesPage.jsx'))
const QueriesPage = lazy(() => import('./pages/QueriesPage.jsx'))
const QueryDetailPage = lazy(() => import('./pages/QueryDetailPage.jsx'))
const SimulatePage = lazy(() => import('./pages/SimulatePage.jsx'))
const SlowLogPage = lazy(() => import('./pages/SlowLogPage.jsx'))
const TeamsPage = lazy(() => import('./pages/TeamsPage.jsx'))
const UsersPage = lazy(() => import('./pages/UsersPage.jsx'))

export default function App() {
  const queryClient = useQueryClient()
  const session = useSession()
  const { pathname } = useLocation()

  useEffect(() => {
    // 세션이 끝나면 다음 사람에게 앞의 데이터가 보이지 않게 비우고 로그인 화면으로 간다
    return useSignOutStore.subscribe(({ count }, previous) => {
      if (count === previous.count) return
      queryClient.removeQueries({ predicate: ({ queryKey }) => queryKey[0] !== 'session' })
      queryClient.setQueryData(['session'], { authenticated: false })
    })
  }, [queryClient])

  if (session.isPending) return <main><Loading /></main>
  if (!session.data) return <main><ErrorMessage error={session.error} onRetry={session.refetch} /></main>
  if (!session.data.authenticated) return <LoginPage session={session.data} />

  const { username, role, teamName, mustChangePassword } = session.data

  async function logout() {
    try {
      await api.logout()
    } finally {
      useSignOutStore.getState().signOut()
    }
  }

  return (
    <div className="shell">
      <header className="sidebar">
        <Link to="/" className="brand"><img src="/favicon.svg" alt="" width="28" height="28" />QuerySentinel</Link>
        {!mustChangePassword && (
          <nav aria-label="주 메뉴">
            <NavItem to="/" icon="dashboard" end>대시보드</NavItem>
            <NavItem to="/diagnose" icon="diagnose">진단</NavItem>
            <NavItem to="/queries" icon="queries">쿼리 관리</NavItem>
            <NavItem to="/indexes" icon="indexes">인덱스 점검</NavItem>
            <NavItem to="/simulate" icon="simulate">미리 시험하기</NavItem>
            {isManager(role) && <NavItem to="/users" icon="users">계정</NavItem>}
            {isManager(role) && <NavItem to="/audit" icon="audit">작업 기록</NavItem>}
            {role === 'OPERATOR' && <NavItem to="/teams" icon="teams">팀</NavItem>}
          </nav>
        )}
        <div className="me">
          <ThemeSwitch />
          {!mustChangePassword && <HealthBar />}
          <div className="who">
            {mustChangePassword ? username : <Link to="/account" aria-label={`내 계정 ${username}`}>{username}</Link>}
            {teamName && <span>{teamName}</span>}
          </div>
          <button type="button" className="small" onClick={logout}>로그아웃</button>
        </div>
      </header>
      <main>
        {/* 이미 확인한 세션이 있으면 다시 확인하지 못해도 쓰던 화면과 입력을 남긴다 */}
        <ErrorMessage error={session.error} onRetry={session.refetch} />
        {!mustChangePassword && <ConnectionNotice role={role} />}
        <PageBoundary key={pathname}>
          <Suspense fallback={<Loading />}>
            {mustChangePassword ? <AccountPage session={session.data} /> : <Routes>
              <Route path="/" element={<DashboardPage />} />
              <Route path="/diagnose" element={<DiagnosePage />} />
              <Route path="/diagnose/:id" element={<DiagnosisPage />} />
              <Route path="/queries" element={<QueriesPage />} />
              <Route path="/queries/import" element={role === 'VIEWER' ? <p className="empty">쿼리를 등록할 권한이 없습니다. <Link to="/queries">쿼리 관리로 가기</Link></p> : <SlowLogPage />} />
              <Route path="/queries/:id" element={<QueryDetailPage />} />
              <Route path="/indexes" element={<IndexesPage />} />
              <Route path="/simulate" element={<SimulatePage />} />
              <Route path="/account" element={<AccountPage session={session.data} />} />
              {isManager(role) && <Route path="/users" element={<UsersPage />} />}
              {isManager(role) && <Route path="/audit" element={<AuditPage />} />}
              {role === 'OPERATOR' && <Route path="/teams" element={<TeamsPage />} />}
              <Route path="*" element={<p className="empty">없는 화면입니다. <Link to="/">대시보드로 가기</Link></p>} />
            </Routes>}
          </Suspense>
        </PageBoundary>
      </main>
    </div>
  )
}

function NavItem({ icon, children, ...link }) {
  return <NavLink {...link}><Icon name={icon} />{children}</NavLink>
}
