import { useQuery } from '@tanstack/react-query'
import { api } from './client.js'
import { spread } from './polling.js'

export function useHealth() {
  return useQuery({ queryKey: ['health'], queryFn: api.health, refetchInterval: spread(60_000) })
}

export const isNotSet = (data) => Object.values(data ?? {}).includes('NOT_SET')

/** 팀에 DB를 아직 연결하지 않았다. DB가 있어야 하는 버튼과 화면은 눌러 보기 전에 막는다. */
export function useNoDatabase() {
  return isNotSet(useHealth().data)
}
