import { useQuery } from '@tanstack/react-query'
import { api } from '../api/client.js'
import { spread } from '../api/polling.js'

const NAMES = { tool: '도구 DB', target: '대상 DB', sandbox: '샌드박스 DB' }

export default function HealthBar() {
  const { data, isError } = useQuery({ queryKey: ['health'], queryFn: api.health, refetchInterval: spread(60_000) })
  if (isError) return <p className="health down">백엔드 연결 안 됨</p>
  if (!data) return <p className="health">연결 확인 중</p>
  const down = Object.keys(data).filter((key) => data[key] !== 'UP')
  if (down.length === 0) return <p className="health">DB 3곳 연결됨</p>
  return <p className="health down">{down.map((key) => NAMES[key]).join(', ')} 연결 안 됨</p>
}
