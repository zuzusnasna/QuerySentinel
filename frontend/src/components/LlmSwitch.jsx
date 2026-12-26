import { useQuery } from '@tanstack/react-query'
import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { useSession } from '../api/useSession.js'
import { ErrorMessage } from './Feedback.jsx'
import { Banner } from '@astryxdesign/core/Banner'

/** 로컬 LLM을 끄고 켠다. 모든 팀에 적용되므로 운영 권한만 바꿀 수 있고, 다른 권한에는 상태만 보인다. */
export default function LlmSwitch() {
  const canTurn = useSession().data?.role === 'OPERATOR'
  const llm = useQuery({ queryKey: ['llm-switch'], queryFn: api.llmSwitch })
  const turn = useAction(api.turnLlm)
  if (!llm.data) return <ErrorMessage error={llm.error} onRetry={llm.refetch} />

  const enabled = turn.isPending ? turn.variables : llm.data.enabled
  return (
    <div className="llm-switch">
      <button type="button" role="switch" className="switch" aria-checked={enabled} disabled={!canTurn || turn.isPending} onClick={() => turn.mutate(!enabled)}>
        <span className="track" aria-hidden="true" />
        로컬 LLM {enabled ? '켜짐' : '꺼짐'}
      </button>
      <p className="muted">
        {enabled ? '규칙으로 고치지 못한 쿼리를 로컬 LLM에도 묻습니다. 답 하나에 몇 분 걸릴 수 있습니다.' : '규칙으로만 수정안을 만듭니다.'}
        {!canTurn && ' 운영 권한이 있는 계정만 바꿀 수 있습니다.'}
      </p>
      {enabled && llm.data.problem && <Banner status="warning" title={`지금은 물을 수 없습니다: ${llm.data.problem}`} />}
      <ErrorMessage error={turn.error} />
    </div>
  )
}
