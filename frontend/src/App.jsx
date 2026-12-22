import { NavLink, Route, Routes, Link } from 'react-router'
import HealthBar from './components/HealthBar.jsx'
import DashboardPage from './pages/DashboardPage.jsx'
import IndexesPage from './pages/IndexesPage.jsx'
import QueriesPage from './pages/QueriesPage.jsx'
import QueryDetailPage from './pages/QueryDetailPage.jsx'

export default function App() {
  return (
    <>
      <header className="topbar">
        <Link to="/" className="brand">QuerySentinel</Link>
        <nav aria-label="주 메뉴">
          <NavLink to="/" end>쿼리 상태</NavLink>
          <NavLink to="/queries" end>쿼리 관리</NavLink>
          <NavLink to="/indexes">인덱스 점검</NavLink>
        </nav>
        <HealthBar />
      </header>
      <main>
        <Routes>
          <Route path="/" element={<DashboardPage />} />
          <Route path="/queries" element={<QueriesPage />} />
          <Route path="/queries/:id" element={<QueryDetailPage />} />
          <Route path="/indexes" element={<IndexesPage />} />
          <Route path="*" element={<p className="empty">없는 화면입니다. <Link to="/">쿼리 상태로 가기</Link></p>} />
        </Routes>
      </main>
    </>
  )
}
