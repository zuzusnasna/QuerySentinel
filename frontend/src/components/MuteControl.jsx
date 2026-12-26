import { useState } from 'react'
import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { useCanEdit } from '../api/useSession.js'
import { formatTime } from '../format.js'
import { ErrorMessage } from './Feedback.jsx'
import Button from './Button.jsx'

/** 이미 아는 문제의 알림을 잠시 끈다. 화면의 판정은 바뀌지 않는다. */
export default function MuteControl({ id, mute }) {
  const [days, setDays] = useState(7)
  const canEdit = useCanEdit()
  const turnOff = useAction(() => api.mute({ id, days }))
  const turnOn = useAction(() => api.unmute(id))
  const busy = turnOff.isPending || turnOn.isPending

  return (
    <div className="mute">
      <div className="row start">
        <span>{mute ? `${formatTime(mute.until)}까지 껐습니다 (${mute.by})` : '켜짐'}</span>
        {canEdit && mute && <Button label="알림 다시 켜기" onClick={() => turnOn.mutate()} disabled={busy} />}
        {canEdit && !mute && (
          <>
            <select aria-label="알림을 끌 기간" value={days} disabled={busy} onChange={(event) => setDays(Number(event.target.value))}>
              {[1, 3, 7, 14, 30].map((each) => <option key={each} value={each}>{each}일</option>)}
            </select>
            <Button label="알림 끄기" onClick={() => turnOff.mutate()} disabled={busy} />
          </>
        )}
      </div>
      {(mute || canEdit) && <p className="muted">판정은 그대로 보입니다. 더 나빠지면 알리고, 정기 점검에서 정상으로 돌아오면 다시 켜집니다.</p>}
      <ErrorMessage error={turnOff.error ?? turnOn.error} />
    </div>
  )
}
