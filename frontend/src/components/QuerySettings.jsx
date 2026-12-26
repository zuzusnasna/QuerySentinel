import { useState } from 'react'
import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { useCanEdit } from '../api/useSession.js'
import { ErrorMessage } from './Feedback.jsx'
import { TextInput } from '@astryxdesign/core/TextInput'
import Button from './Button.jsx'

const GUIDE = '시간 기준을 정하면 배율 대신 이 값으로 판정합니다. 조회 행 수와 전체 스캔 판정은 그대로입니다.'

/** 쿼리마다 따로 정하는 시간 판정 기준과 담당자 */
export default function QuerySettings({ query }) {
  const canEdit = useCanEdit()
  const { warnMs, failMs, owner } = query
  return (
    <section>
      <h2>판정 기준과 담당자</h2>
      {canEdit ? <SettingsForm query={query} /> : (
        <dl className="sheet">
          <div><dt>경고 기준</dt><dd>{warnMs == null ? '정하지 않음' : `${warnMs} ms`}</dd></div>
          <div><dt>실패 기준</dt><dd>{failMs == null ? '정하지 않음' : `${failMs} ms`}</dd></div>
          <div><dt>담당자</dt><dd>{owner ?? '정하지 않음'}</dd></div>
        </dl>
      )}
      <p className="muted">{GUIDE}</p>
    </section>
  )
}

function SettingsForm({ query }) {
  const [form, setForm] = useState({ warnMs: query.warnMs ?? '', failMs: query.failMs ?? '', owner: query.owner ?? '' })
  const save = useAction(api.saveSettings)
  const field = (name) => ({ htmlName: name, value: String(form[name]), onChange: (value) => setForm({ ...form, [name]: value }) })
  const time = { type: 'number', min: 0.001, max: 600000, step: 'any', placeholder: '비우면 배율로 판정' }

  function submit(event) {
    event.preventDefault()
    const ms = (value) => (value === '' ? null : Number(value))
    save.mutate({ id: query.id, warnMs: ms(form.warnMs), failMs: ms(form.failMs), owner: form.owner.trim() || null })
  }

  return (
    <form className="form narrow" onSubmit={submit}>
      <div className="fields">
        <TextInput label="경고 기준 (ms)" {...field('warnMs')} {...time} />
        <TextInput label="실패 기준 (ms)" {...field('failMs')} {...time} />
        <TextInput label="담당자" {...field('owner')} maxLength={50} autoComplete="off" />
      </div>
      <div className="row start">
        <Button type="submit" disabled={save.isPending} label={save.isPending ? '저장 중' : '저장'} />
        {save.isSuccess && <span role="status">저장했습니다. 다음 점검부터 적용합니다.</span>}
      </div>
      <ErrorMessage error={save.error} />
    </form>
  )
}
