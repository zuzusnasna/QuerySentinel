import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router'
import { api } from '../api/client.js'
import { pollWhile } from '../api/polling.js'
import { useAction } from '../api/useAction.js'
import { isInProgress } from '../api/verification.js'
import { formatCount, formatImprovement, formatMs } from '../format.js'
import BeforeAfter from './BeforeAfter.jsx'
import { ErrorMessage } from './Feedback.jsx'
import { ProgressBar } from '@astryxdesign/core/ProgressBar'
import { Banner } from '@astryxdesign/core/Banner'
import Button from './Button.jsx'

/** 많이 달라진 쿼리부터 보이게, 읽은 행이나 시간이 몇 배 달라졌는지 */
function change({ beforeRows, afterRows, beforeMs, afterMs }) {
  const times = (before, after) => Math.abs(Math.log((after || 0.01) / (before || 0.01)))
  // 같은 만큼 읽었으면 시간 차이는 대부분 측정 오차라 뒤로 보낸다
  return beforeRows === afterRows ? 0 : times(beforeRows, afterRows) + times(beforeMs, afterMs)
}

/** 같은 만큼 읽었으면 시간 차이를 개선이나 악화로 내세우지 않는다 */
function changeNote({ beforeRows, afterRows }, before, after) {
  if (!before || after == null) return null
  if (beforeRows === afterRows) return before === after ? { note: '변화 없음', noteTone: 'muted' } : null
  return { note: formatImprovement((1 - after / before) * 100), noteTone: after < before ? 'ok' : 'warn' }
}

/** 권하는 DDL을 임시 스키마에 적용해 감시 쿼리가 실제로 얼마나 달라지는지 그 자리에서 잰다. */
export default function SandboxTrial({ ddl }) {
  const start = useAction(() => api.tryDdl(ddl))
  const id = start.data?.id
  const [refetchInterval] = useState(() => pollWhile((experiments) => experiments.some(isInProgress)))
  const experiments = useQuery({ queryKey: ['experiments', 'DDL'], queryFn: () => api.experiments('DDL'), enabled: id != null, refetchInterval })
  const result = experiments.data?.find((each) => each.id === id)
  const running = start.isPending || (id != null && !experiments.isError && (!result || isInProgress(result)))
  return (
    <div className="trial">
      <div className="row start">
        <Button variant="primary" disabled={running} onClick={() => start.mutate()} label={running ? '샌드박스에서 측정 중' : result ? '다시 측정' : '샌드박스에서 측정하기'} />
        <span className="muted">이 테이블을 쓰는 감시 쿼리를 복제한 임시 스키마에서 측정합니다. 대상 DB는 바뀌지 않습니다.</span>
      </div>
      {running && <ProgressBar className="progress" label="진행 중" isLabelHidden isIndeterminate />}
      <ErrorMessage error={start.error ?? experiments.error} />
      {result && !running && (
        <section aria-label="샌드박스 실측">
          {result.message && <Banner status="warning" title={result.message} />}
          {result.impacts?.toSorted((a, b) => change(b) - change(a)).map((impact) => (
            <div className="impact" key={impact.queryId}>
              <Link className="name" to={`/queries/${impact.queryId}`}>{impact.name}</Link>
              <BeforeAfter beforeLabel="적용 전" afterLabel="적용 후" tone={impact.status === 'OK' ? 'ok' : impact.status.toLowerCase()} rows={[
                { label: '시간', before: impact.beforeMs, after: impact.afterMs, format: formatMs, ...changeNote(impact, impact.beforeMs, impact.afterMs) },
                { label: '조회 행', before: impact.beforeRows, after: impact.afterRows, format: formatCount, ...changeNote(impact, impact.beforeRows, impact.afterRows) },
              ]} />
            </div>
          ))}
          {result.notes?.map((note) => <p key={note} className="muted">{note}</p>)}
        </section>
      )}
    </div>
  )
}
