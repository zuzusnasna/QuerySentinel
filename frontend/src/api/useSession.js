import { useQuery } from '@tanstack/react-query'
import { api } from './client.js'

export const ROLES = {
  VIEWER: { label: '보기', description: '결과를 보기만 합니다.' },
  EDITOR: { label: '작업', description: '쿼리를 등록·삭제하고 점검, 검증, 시험을 실행합니다.' },
  ADMIN: { label: '관리', description: '작업 권한에 더해 자기 팀의 계정을 관리하고 작업 기록을 봅니다.' },
  OPERATOR: { label: '운영', description: '모든 팀의 계정을 관리하고, 팀을 만들어 DB와 알림을 연결합니다.' },
}

export function isManager(role) {
  return role === 'ADMIN' || role === 'OPERATOR'
}

export function useSession() {
  return useQuery({ queryKey: ['session'], queryFn: api.session })
}

/** 버튼을 숨기는 데만 쓴다. 권한은 서버가 다시 확인한다. */
export function useCanEdit() {
  return useSession().data?.role !== 'VIEWER'
}
