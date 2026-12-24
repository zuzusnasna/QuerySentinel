import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import LlmSwitch from '../components/LlmSwitch.jsx'
import { formatCount } from '../format.js'

const FORMS = { rename: RenameForm, connect: ConnectionForm, alert: AlertForm }

export default function TeamsPage() {
  const teams = useQuery({ queryKey: ['teams'], queryFn: api.teams })
  return (
    <>
      <div className="split form-split">
        <div className="guide">
          <h1>팀</h1>
          <p>팀마다 쿼리, 측정 결과, 작업 기록이 나뉘고 서로 볼 수 없습니다.</p>
          <p>팀을 만든 뒤 DB를 연결하고, 계정 화면에서 사람을 배정하세요.</p>
        </div>
        <CreateForm />
      </div>
      <section>
        <h2>등록된 팀</h2>
        {teams.isPending && <Loading />}
        <ErrorMessage error={teams.error} onRetry={teams.refetch} />
        {teams.data && <TeamTable teams={teams.data} />}
      </section>
      <section>
        <h2>로컬 LLM</h2>
        <LlmSwitch />
      </section>
    </>
  )
}

function CreateForm() {
  const [name, setName] = useState('')
  const create = useAction(api.createTeam, { onSuccess: () => setName('') })

  function submit(event) {
    event.preventDefault()
    create.mutate({ name: name.trim() })
  }

  return (
    <form className="form" onSubmit={submit}>
      <label>
        새 팀 이름
        <input value={name} onChange={(event) => setName(event.target.value)} autoComplete="off" required />
      </label>
      <div className="row start">
        <button type="submit" className="primary" disabled={create.isPending}>{create.isPending ? '만드는 중' : '팀 만들기'}</button>
        {create.isSuccess && <span role="status">{create.data.name} 팀을 만들었습니다.</span>}
      </div>
      <ErrorMessage error={create.error} />
    </form>
  )
}

function TeamTable({ teams }) {
  const [editing, setEditing] = useState(null)
  const [saved, setSaved] = useState(null)
  const test = useAction(api.testTeamAlert, { onSuccess: () => setSaved('시험 알림을 보냈습니다. 받는 곳에서 확인하세요.') })
  const team = teams.find(({ id }) => id === editing?.id)
  const Form = editing && FORMS[editing.form]

  function open(id, form) {
    setSaved(null)
    test.reset()
    setEditing({ id, form })
  }

  function finish(message) {
    setSaved(message)
    setEditing(null)
  }

  return (
    <>
      <div className="table-scroll">
        <table className="stack">
          <thead>
            <tr>
              <th scope="col">이름</th>
              <th scope="col">계정</th>
              <th scope="col">DB</th>
              <th scope="col">알림</th>
              <th scope="col"><span className="visually-hidden">작업</span></th>
            </tr>
          </thead>
          <tbody>
            {teams.map(({ id, name, members, isDefault, connection, alertSet }) => (
              <tr key={id}>
                <td data-label="이름"><strong>{name}</strong></td>
                <td data-label="계정" className="nowrap">{formatCount(members)}명</td>
                <td data-label="DB">{isDefault ? '서버 설정 사용' : connection ? `${connection.engine === 'POSTGRES' ? 'PostgreSQL ' : ''}${connection.host}:${connection.port}/${connection.database ? `${connection.database}/` : ''}${connection.schema}` : '연결 전'}</td>
                <td data-label="알림" className="nowrap">{isDefault ? '서버 설정 사용' : alertSet ? '켜짐' : '꺼짐'}</td>
                <td>
                  <div className="actions">
                    <button type="button" className="small" aria-label={`${name} 이름 변경`} onClick={() => open(id, 'rename')}>이름 변경</button>
                    {!isDefault && (
                      <>
                        <button type="button" className="small" aria-label={`${name} DB 연결`} onClick={() => open(id, 'connect')}>DB 연결</button>
                        <button type="button" className="small" aria-label={`${name} 알림 설정`} onClick={() => open(id, 'alert')}>알림 설정</button>
                      </>
                    )}
                    {(isDefault || alertSet) && <button type="button" className="small" aria-label={`${name} 시험 알림 보내기`} disabled={test.isPending}
                      onClick={() => { setSaved(null); test.mutate(id) }}>시험 알림</button>}
                  </div>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <ErrorMessage error={test.error} />
      {saved && <p role="status">{saved}</p>}
      {team && <Form key={`${team.id} ${editing.form}`} team={team} onSaved={finish} onClose={() => setEditing(null)} />}
    </>
  )
}

function RenameForm({ team, onSaved, onClose }) {
  const [name, setName] = useState(team.name)
  const rename = useAction(api.renameTeam, { onSuccess: () => onSaved('팀 이름을 바꿨습니다.') })

  function submit(event) {
    event.preventDefault()
    rename.mutate({ id: team.id, name: name.trim() })
  }

  return (
    <form className="form narrow" onSubmit={submit}>
      <label>
        {team.name}의 새 이름
        <input value={name} onChange={(event) => setName(event.target.value)} autoComplete="off" required autoFocus />
      </label>
      <Buttons label="이름 바꾸기" action={rename} onClose={onClose} />
    </form>
  )
}

const DEFAULT_PORTS = { MYSQL: 3306, POSTGRES: 5432 }

function ConnectionForm({ team, onSaved, onClose }) {
  const { engine = 'MYSQL', host = '', port = DEFAULT_PORTS[engine], schema = '', targetUsername = '', sandboxUsername = '' } = team.connection ?? {}
  const [database, setDatabase] = useState(team.connection?.database ?? '')
  const [form, setForm] = useState({ engine, host, port, schema, targetUsername, targetPassword: '', sandboxUsername, sandboxPassword: '' })
  const connect = useAction(api.connectTeam, { onSuccess: () => onSaved(`${team.name} 팀의 DB를 연결했습니다.`) })
  const change = (event) => setForm({ ...form, [event.target.name]: event.target.value })
  const postgres = form.engine === 'POSTGRES'

  function changeEngine({ target }) {
    // 포트를 직접 바꿨으면 그대로 둔다
    const port = Number(form.port) === DEFAULT_PORTS[form.engine] ? DEFAULT_PORTS[target.value] : form.port
    setForm({ ...form, engine: target.value, port })
  }

  const field = (name) => ({ name, value: form[name], onChange: change, required: true, autoComplete: 'off', autoCapitalize: 'none', spellCheck: false })
  const secret = (name) => ({ ...field(name), type: 'password', autoComplete: 'new-password' })

  function submit(event) {
    event.preventDefault()
    connect.mutate({ ...form, ...(postgres && { database }), id: team.id, port: Number(form.port) })
  }

  return (
    <form className="form" onSubmit={submit}>
      <h3>{team.name} DB 연결</h3>
      <p className="prose muted">저장하기 전에 실제로 접속해 봅니다. 비밀번호는 다시 보여주지 않으므로 바꿀 때마다 새로 입력하세요.</p>
      <div className="fields">
        <label>
          DB 종류
          <select value={form.engine} onChange={changeEngine} autoFocus>
            <option value="MYSQL">MySQL</option>
            <option value="POSTGRES">PostgreSQL</option>
          </select>
        </label>
        <label>호스트<input {...field('host')} /></label>
        <label>포트<input {...field('port')} type="number" min={1} max={65535} /></label>
        {postgres && <label>데이터베이스<input {...field('database')} value={database} onChange={(event) => setDatabase(event.target.value)} /></label>}
        <label>스키마<input {...field('schema')} /></label>
        <label>대상 DB 아이디<input {...field('targetUsername')} /></label>
        <label>대상 DB 비밀번호<input {...secret('targetPassword')} /></label>
        <label>샌드박스 DB 아이디<input {...field('sandboxUsername')} /></label>
        <label>샌드박스 DB 비밀번호<input {...secret('sandboxPassword')} /></label>
      </div>
      <Buttons label="접속해 보고 저장" pendingLabel="접속해 보는 중" action={connect} onClose={onClose} />
    </form>
  )
}

function AlertForm({ team, onSaved, onClose }) {
  const [webhookUrl, setWebhookUrl] = useState('')
  const alert = useAction(api.setTeamAlert, {
    onSuccess: (_, sent) => onSaved(sent.webhookUrl ? `${team.name} 팀의 알림을 켰습니다.` : `${team.name} 팀의 알림을 껐습니다.`),
  })

  function submit(event) {
    event.preventDefault()
    alert.mutate({ id: team.id, webhookUrl })
  }

  return (
    <form className="form narrow" onSubmit={submit}>
      <label>
        {team.name}의 웹훅 주소
        <input type="url" value={webhookUrl} onChange={(event) => setWebhookUrl(event.target.value)} pattern="https://.+" title="https://로 시작하는 주소"
          placeholder="https://" autoComplete="off" required autoFocus />
      </label>
      <Buttons label="알림 저장" action={alert} onClose={onClose}>
        {team.alertSet && <button type="button" disabled={alert.isPending} onClick={() => alert.mutate({ id: team.id, webhookUrl: '' })}>알림 끄기</button>}
      </Buttons>
    </form>
  )
}

function Buttons({ label, pendingLabel = '저장 중', action, onClose, children }) {
  return (
    <>
      <div className="row start">
        <button type="submit" className="primary" disabled={action.isPending}>{action.isPending ? pendingLabel : label}</button>
        {children}
        <button type="button" onClick={onClose}>취소</button>
      </div>
      <ErrorMessage error={action.error} />
    </>
  )
}
