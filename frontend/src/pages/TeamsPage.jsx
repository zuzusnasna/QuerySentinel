import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { api } from '../api/client.js'
import { useAction } from '../api/useAction.js'
import { ErrorMessage, Loading } from '../components/Feedback.jsx'
import LlmSwitch from '../components/LlmSwitch.jsx'
import { formatCount } from '../format.js'
import { TableHeader, TableBody, TableRow, TableHeaderCell, TableCell, Table } from '@astryxdesign/core/Table'
import { TextInput } from '@astryxdesign/core/TextInput'
import Button from '../components/Button.jsx'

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
      <TextInput label="새 팀 이름" value={name} onChange={setName} autoComplete="off" required />
      <div className="row start">
        <Button type="submit" variant="primary" disabled={create.isPending} label={create.isPending ? '만드는 중' : '팀 만들기'} />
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
      <Table className="stack">
          <TableHeader>
            <TableRow>
              <TableHeaderCell scope="col">이름</TableHeaderCell>
              <TableHeaderCell scope="col">계정</TableHeaderCell>
              <TableHeaderCell scope="col">DB</TableHeaderCell>
              <TableHeaderCell scope="col">알림</TableHeaderCell>
              <TableHeaderCell scope="col"><span className="visually-hidden">작업</span></TableHeaderCell>
            </TableRow>
          </TableHeader>
          <TableBody>
            {teams.map(({ id, name, members, isDefault, serverDatabase, connection, alertSet }) => (
              <TableRow key={id}>
                <TableCell data-label="이름"><strong>{name}</strong></TableCell>
                <TableCell data-label="계정" className="nowrap">{formatCount(members)}명</TableCell>
                <TableCell data-label="DB">{serverDatabase ? '서버 설정 사용' : connection ? `${connection.engine === 'POSTGRES' ? 'PostgreSQL ' : ''}${connection.host}:${connection.port}/${connection.database ? `${connection.database}/` : ''}${connection.schema}` : '연결 전'}</TableCell>
                <TableCell data-label="알림" className="nowrap">{isDefault ? '서버 설정 사용' : alertSet ? '켜짐' : '꺼짐'}</TableCell>
                <TableCell>
                  <div className="actions">
                    <Button size="sm" label={`${name} 이름 변경`} onClick={() => open(id, 'rename')}>이름 변경</Button>
                    {!serverDatabase && <Button size="sm" label={`${name} DB 연결`} onClick={() => open(id, 'connect')}>DB 연결</Button>}
                    {!isDefault && <Button size="sm" label={`${name} 알림 설정`} onClick={() => open(id, 'alert')}>알림 설정</Button>}
                    {(isDefault || alertSet) && <Button size="sm" label={`${name} 시험 알림 보내기`} disabled={test.isPending}
                      onClick={() => { setSaved(null); test.mutate(id) }}>시험 알림</Button>}
                  </div>
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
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
      <TextInput label={`${team.name}의 새 이름`} value={name} onChange={setName} autoComplete="off" required hasAutoFocus />
      <Buttons label="이름 바꾸기" action={rename} onClose={onClose} />
    </form>
  )
}

const DEFAULT_PORTS = { MYSQL: 3306, POSTGRES: 5432, SQLSERVER: 1433, ORACLE: 2484 }

function ConnectionForm({ team, onSaved, onClose }) {
  const { engine = 'MYSQL', insecureTransport = false, host = '', port = DEFAULT_PORTS[engine], schema = '', targetUsername = '', sandboxUsername = '' } = team.connection ?? {}
  const [database, setDatabase] = useState(team.connection?.database ?? '')
  const [form, setForm] = useState({ engine, host, port, schema, targetUsername, targetPassword: '', sandboxUsername, sandboxPassword: '', insecureTransport })
  const connect = useAction(api.connectTeam, { onSuccess: () => onSaved(`${team.name}의 DB를 연결했습니다.`) })
  const indexOnly = form.engine === 'SQLSERVER' || form.engine === 'ORACLE'
  // MySQL은 스키마가 곧 데이터베이스다
  const needsDatabase = form.engine !== 'MYSQL'

  function changeEngine({ target }) {
    // 포트를 직접 바꿨으면 그대로 둔다
    const port = Number(form.port) === DEFAULT_PORTS[form.engine] ? DEFAULT_PORTS[target.value] : form.port
    setForm({ ...form, engine: target.value, port })
  }

  const field = (name) => ({
    htmlName: name, value: String(form[name]), onChange: (value) => setForm({ ...form, [name]: value }),
    required: true, autoComplete: 'off', autoCapitalize: 'none', spellCheck: false,
  })
  const secret = (name) => ({ ...field(name), type: 'password', autoComplete: 'new-password' })

  function submit(event) {
    event.preventDefault()
    const { insecureTransport, ...rest } = form
    connect.mutate({ ...rest, ...((indexOnly || (form.engine === 'MYSQL' && insecureTransport)) && { insecureTransport }), ...(needsDatabase && { database }), id: team.id, port: Number(form.port) })
  }

  return (
    <form className="form" onSubmit={submit}>
      <h3>{team.name} DB 연결</h3>
      <p className="prose muted">저장하기 전에 실제로 접속해 봅니다. 비밀번호는 다시 보여주지 않으므로 바꿀 때마다 새로 입력하세요.</p>
      <div className="fields">
        <label>
          DB 종류
          <select value={form.engine} onChange={changeEngine} autoFocus>
            <option value="MYSQL">MySQL · MariaDB</option>
            <option value="POSTGRES">PostgreSQL</option>
            <option value="SQLSERVER">SQL Server</option>
            <option value="ORACLE">Oracle</option>
          </select>
        </label>
        <TextInput label="호스트" {...field('host')} />
        <TextInput label="포트" {...field('port')} type="number" min={1} max={65535} />
        {needsDatabase && <TextInput label={form.engine === 'ORACLE' ? '서비스 이름' : '데이터베이스'} {...field('database')} value={database} onChange={setDatabase} />}
        <TextInput label="스키마" {...field('schema')} />
        <TextInput label="대상 DB 아이디" {...field('targetUsername')} />
        <TextInput label="대상 DB 비밀번호" {...secret('targetPassword')} />
        <TextInput label="샌드박스 DB 아이디" {...field('sandboxUsername')} />
        <TextInput label="샌드박스 DB 비밀번호" {...secret('sandboxPassword')} />
      </div>
      {form.engine === 'MYSQL' && <p className="prose muted">MariaDB는 서버를 performance_schema=ON으로 띄워야 실행 통계 진단과 미사용 인덱스 점검이 됩니다. 측정과 검증은 꺼져 있어도 됩니다.</p>}
      {indexOnly && <p className="prose muted">SQL Server와 Oracle은 인덱스 수정안과 검증까지만 됩니다. 쿼리 재작성, LLM 수정안, 실행 통계 진단, 인덱스 사용 점검, 스키마 변경·데이터 증가 시험, 슬로우 로그는 아직 없습니다.</p>}
      {form.engine !== 'POSTGRES' && <>
        <label>
          <input type="checkbox" checked={form.insecureTransport} onChange={({ target }) => setForm({ ...form, insecureTransport: target.checked })} />
          {form.engine === 'ORACLE' ? ' 암호화 없이 연결 (시험용)' : ' 서버 인증서를 확인하지 않음 (시험용)'}
        </label>
        <p className="prose muted">{form.engine === 'ORACLE'
          ? '기본은 TCPS(보통 2484)이며 서버 인증서를 확인합니다. 암호화 없는 연결은 보통 1521 포트입니다.'
          : '기본은 암호화하고 서버 인증서를 확인합니다. 사설 CA는 QuerySentinel을 실행하는 Java의 신뢰 저장소에 넣으세요.'}</p>
      </>}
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
      <TextInput label={`${team.name}의 웹훅 주소`} type="url" value={webhookUrl} onChange={setWebhookUrl} pattern="https://.+" title="https://로 시작하는 주소"
        placeholder="https://" autoComplete="off" required hasAutoFocus />
      <Buttons label="알림 저장" action={alert} onClose={onClose}>
        {team.alertSet && <Button label="알림 끄기" disabled={alert.isPending} onClick={() => alert.mutate({ id: team.id, webhookUrl: '' })} />}
      </Buttons>
    </form>
  )
}

function Buttons({ label, pendingLabel = '저장 중', action, onClose, children }) {
  return (
    <>
      <div className="row start">
        <Button type="submit" variant="primary" disabled={action.isPending} label={action.isPending ? pendingLabel : label} />
        {children}
        <Button label="취소" onClick={onClose} />
      </div>
      <ErrorMessage error={action.error} />
    </>
  )
}
