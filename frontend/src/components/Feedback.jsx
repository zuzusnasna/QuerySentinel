import { Banner } from '@astryxdesign/core/Banner'
import { Spinner } from '@astryxdesign/core/Spinner'
import Button from './Button.jsx'

export function Loading({ children = '불러오는 중입니다.' }) {
  return <div role="status"><Spinner size="sm" label={children} /></div>
}

export function ErrorMessage({ error, onRetry }) {
  if (!error) return null
  return <Banner status="error" role="alert" title={error.message} endContent={onRetry && <Button label="다시 시도" onClick={() => onRetry()} />} />
}
