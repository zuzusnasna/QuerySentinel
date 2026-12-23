/** 테이블이 많을 때 네 개씩 넘긴다. 한 묶음이면 보이지 않는다. */
export default function Pager({ page, pages, turn }) {
  if (pages.length < 2) return null
  return (
    <nav className="pager" aria-label="테이블 넘기기">
      <button type="button" onClick={() => turn(page - 1)} disabled={page === 0}>이전 테이블</button>
      <span aria-live="polite">{pages.length}쪽 중 {page + 1}쪽</span>
      <button type="button" onClick={() => turn(page + 1)} disabled={page === pages.length - 1}>다음 테이블</button>
    </nav>
  )
}
