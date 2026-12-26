import { EmptyState } from '@astryxdesign/core/EmptyState'
import { LinkProvider } from '@astryxdesign/core/Link'
import { TopNavItem } from '@astryxdesign/core/TopNav'
import { useQueryClient } from '@tanstack/react-query'
import { lazy, Suspense, useEffect } from 'react'
import { Route, Routes, Link, useLocation } from 'react-router'
import { api } from './api/client.js'
import { useSignOutStore } from './api/signOutStore.js'
import { isManager, useSession } from './api/useSession.js'
import Button from './components/Button.jsx'
import { ErrorMessage, Loading } from './components/Feedback.jsx'
import HealthBar, { ConnectionNotice } from './components/HealthBar.jsx'
import ThemeSwitch from './components/ThemeSwitch.jsx'
import RouterAnchor from './components/RouterAnchor.jsx'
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
const TokensPage = lazy(() => import('./pages/TokensPage.jsx'))
const UsersPage = lazy(() => import('./pages/UsersPage.jsx'))

// 화면 읽기 프로그램과 브라우저 탭에서 화면을 구분할 수 있게 한다
const TITLES = [['/queries/import', '느린 쿼리 가져오기'], ['/queries/', '쿼리 상세'], ['/queries', '쿼리 관리'], ['/diagnose/', '진단 결과'], ['/diagnose', '진단'],
  ['/indexes', '인덱스 점검'], ['/simulate', '미리 시험하기'], ['/users', '계정'], ['/audit', '작업 기록'], ['/tokens', 'API 토큰'], ['/teams', '팀'], ['/account', '내 계정']]

export default function App() {
  const queryClient = useQueryClient()
  const session = useSession()
  const { pathname } = useLocation()
  const title = session.data?.authenticated === false ? '로그인' : pathname === '/' ? '대시보드' : TITLES.find(([path]) => pathname.startsWith(path))?.[1]

  useEffect(() => {
    document.title = title ? `${title} - QuerySentinel` : 'QuerySentinel'
  }, [title])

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
    <LinkProvider component={RouterAnchor}>
    <div className="shell">
      <header className="topbar">
        <Link to="/" className="brand">QuerySentinel</Link>
        {!mustChangePassword && (
          <nav aria-label="주 메뉴">
            <NavItem to="/" label="대시보드" />
            <NavItem to="/diagnose" label="진단" />
            <NavItem to="/queries" label="쿼리 관리" />
            <NavItem to="/indexes" label="인덱스 점검" />
            <NavItem to="/simulate" label="미리 시험하기" />
            {isManager(role) && <NavItem to="/users" label="계정" />}
            {isManager(role) && <NavItem to="/audit" label="작업 기록" />}
            {isManager(role) && <NavItem to="/tokens" label="API 토큰" />}
            {role === 'OPERATOR' && <NavItem to="/teams" label="팀" />}
          </nav>
        )}
        <div className="me">
          <ThemeSwitch />
          {!mustChangePassword && <HealthBar />}
          <div className="who">
            {mustChangePassword ? username : <Link to="/account" aria-label={`내 계정 ${username}`}>{username}</Link>}
            {teamName && <span>{teamName}</span>}
          </div>
          <Button label="로그아웃" variant="ghost" size="sm" onClick={logout} />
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
              <Route path="/queries/import" element={role === 'VIEWER' ? <EmptyState title="쿼리를 등록할 권한이 없습니다." actions={<Button label="쿼리 관리로 가기" href="/queries" />} /> : <SlowLogPage />} />
              <Route path="/queries/:id" element={<QueryDetailPage />} />
              <Route path="/indexes" element={<IndexesPage />} />
              <Route path="/simulate" element={<SimulatePage />} />
              <Route path="/account" element={<AccountPage session={session.data} />} />
              {isManager(role) && <Route path="/users" element={<UsersPage />} />}
              {isManager(role) && <Route path="/audit" element={<AuditPage />} />}
              {isManager(role) && <Route path="/tokens" element={<TokensPage />} />}
              {role === 'OPERATOR' && <Route path="/teams" element={<TeamsPage />} />}
              <Route path="*" element={<EmptyState title="없는 화면입니다." headingLevel={1} actions={<Button label="대시보드로 가기" href="/" />} />} />
            </Routes>}
          </Suspense>
        </PageBoundary>
      </main>
    </div>
    </LinkProvider>
  )
}

function NavItem({ to, label }) {
  const { pathname } = useLocation()
  const selected = to === '/' ? pathname === '/' : pathname === to || pathname.startsWith(`${to}/`)
  return <TopNavItem href={to} label={label} isSelected={selected} />
}
