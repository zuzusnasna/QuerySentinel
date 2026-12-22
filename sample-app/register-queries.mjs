// 샘플 쿼리를 등록하고 기준을 측정한다. 백엔드가 떠 있어야 한다.
// 사용법: node --env-file=.env sample-app/register-queries.mjs [http://localhost:8081]
// admin 비밀번호를 화면에서 바꿨다면 QS_USERNAME과 QS_PASSWORD를 환경변수로 준다.
import { readFile } from 'node:fs/promises'

const api = `${process.argv[2] ?? 'http://localhost:8081'}/api`
const cookies = new Map()

async function request(method, path, body) {
  const response = await fetch(api + path, {
    method,
    headers: {
      ...(body instanceof URLSearchParams ? {} : { 'Content-Type': 'application/json' }),
      Cookie: [...cookies].map(([name, value]) => `${name}=${value}`).join('; '),
      'X-XSRF-TOKEN': cookies.get('XSRF-TOKEN') ?? '',
    },
    body: body instanceof URLSearchParams ? body : body && JSON.stringify(body),
  })
  for (const cookie of response.headers.getSetCookie()) {
    const [, name, value] = cookie.match(/^([^=]+)=([^;]*)/)
    cookies.set(name, value)
  }
  const text = await response.text()
  const data = text ? JSON.parse(text) : null
  if (!response.ok) throw Object.assign(new Error(data?.detail ?? `HTTP ${response.status}`), { status: response.status })
  return data
}

const post = (path, body) => request('POST', path, body)

if (!process.env.QS_PASSWORD) throw new Error('QS_PASSWORD가 없습니다. node --env-file=.env로 실행하세요.')
await request('GET', '/session')
await post('/login', new URLSearchParams({ username: process.env.QS_USERNAME ?? 'admin', password: process.env.QS_PASSWORD }))
await request('GET', '/session')

const queries = JSON.parse(await readFile(new URL('./queries.json', import.meta.url), 'utf8'))
for (const query of queries) {
  try {
    const { id } = await post('/queries', query)
    const baseline = await post(`/queries/${id}/baseline`)
    console.log(`등록: ${query.name} (기준 ${baseline.execTimeMs.toFixed(2)}ms, ${baseline.rowsExamined}행)`)
  } catch (error) {
    if (error.status !== 409) throw error
    console.log(`건너뜀: ${query.name} (${error.message})`)
  }
}
