export function Loading({ children = '불러오는 중입니다.' }) {
  return <p className="muted" role="status">{children}</p>
}

export function ErrorMessage({ error, onRetry }) {
  if (!error) return null
  return (
    <div className="notice critical" role="alert">
      <span>{error.message}</span>
      {onRetry && <button type="button" onClick={onRetry}>다시 시도</button>}
    </div>
  )
}
