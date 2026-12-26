import { Banner } from '@astryxdesign/core/Banner'
import { Link as TextLink } from '@astryxdesign/core/Link'
import { useQuery } from '@tanstack/react-query'
import { api } from '../api/client.js'
import { spread } from '../api/polling.js'
import Owl from './Owl.jsx'

const NAMES = { tool: '도구 DB', target: '대상 DB', sandbox: '샌드박스 DB' }

function useHealth() {
  return useQuery({ queryKey: ['health'], queryFn: api.health, refetchInterval: spread(60_000) })
}

const notSet = (data) => Object.values(data ?? {}).includes('NOT_SET')

export default function HealthBar() {
  const { data, isError } = useHealth()
  if (isError) return <p className="health down">백엔드 연결 안 됨</p>
  if (!data) return <p className="health">연결 확인 중</p>
  const down = Object.keys(data).filter((key) => !['UP', 'NOT_SET'].includes(data[key]))
  if (down.length > 0) return <p className="health down">{down.map((key) => NAMES[key]).join(', ')} 연결 안 됨</p>
  if (notSet(data)) return <p className="health">팀 DB 연결 전</p>
  return <p className="health"><Owl database size={18} />DB 3곳 연결됨</p>
}

/** 팀에 DB가 아직 없는 것은 장애가 아니므로 할 일을 알린다. */
export function ConnectionNotice({ role }) {
  const { data } = useHealth()
  if (!notSet(data)) return null
  return (
    <Banner status="warning" role="status" title={role === 'OPERATOR'
      ? <>이 팀에 연결된 DB가 없습니다. <TextLink href="/teams" hasUnderline>팀 화면</TextLink>에서 연결하세요.</>
      : '이 팀에 연결된 DB가 없습니다. 운영 담당자에게 DB 연결을 요청하세요.'} />
  )
}
