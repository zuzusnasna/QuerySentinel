import { useQuery } from '@tanstack/react-query'
import { api } from '../api/client.js'

const NAMES = { tool: '도구 DB', target: '대상 DB', sandbox: '샌드박스 DB' }

export default function HealthBar() {
  const { data, isError } = useQuery({ queryKey: ['health'], queryFn: api.health, refetchInterval: 30_000 })
  if (isError) return <p className="health"><Dot up={false} />백엔드 연결 안 됨</p>
  if (!data) return <p className="health">연결 확인 중</p>
  return (
    <p className="health">
      {Object.entries(data).map(([key, status]) => (
        <span key={key}><Dot up={status === 'UP'} />{NAMES[key]} {status === 'UP' ? '연결됨' : '연결 안 됨'}</span>
      ))}
    </p>
  )
}

function Dot({ up }) {
  return <span className={`dot ${up ? 'good' : 'critical'}`} aria-hidden="true" />
}
