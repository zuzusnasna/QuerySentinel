import { useSignOutStore } from './signOutStore.js'

/** 서버가 쿠키로 준 CSRF 토큰. 상태를 바꾸는 요청에는 헤더로 돌려보내야 한다. */
function csrfHeader() {
  const token = document.cookie.split('; ').find((each) => each.startsWith('XSRF-TOKEN='))
  return token ? { 'X-XSRF-TOKEN': decodeURIComponent(token.slice('XSRF-TOKEN='.length)) } : {}
}

/** 서버가 준 오류 설명(detail)을 메시지로 담아 던진다. body가 URLSearchParams면 폼으로, Blob이면 그대로 보낸다. */
async function request(method, path, body) {
  const raw = body instanceof URLSearchParams || body instanceof Blob
  let response
  try {
    response = await fetch(`/api${path}`, {
      method,
      headers: {
        ...(body === undefined || raw ? {} : { 'Content-Type': 'application/json' }),
        ...(body instanceof Blob && { 'Content-Type': 'application/octet-stream' }),
        ...(method === 'GET' ? {} : csrfHeader()),
      },
      body: body === undefined || raw ? body : JSON.stringify(body),
    })
  } catch {
    throw new Error('백엔드에 연결할 수 없습니다. 서버가 켜져 있는지 확인하세요.')
  }
  const text = await response.text()
  let data = null
  try {
    data = text ? JSON.parse(text) : null
  } catch {
    // 프록시가 돌려준 HTML 같은 응답은 아래에서 상태 코드로 알린다
  }
  if (!response.ok) {
    if (response.status === 401 && !data?.detail) {
      useSignOutStore.getState().signOut()
      throw new Error('로그인이 만료됐습니다. 다시 로그인하세요.')
    }
    throw new Error(data?.detail ?? `백엔드가 응답하지 않습니다 (HTTP ${response.status}).`)
  }
  return data
}

/** 값이 있는 조건만 주소에 붙인다. */
function queryString(filters) {
  const params = new URLSearchParams(Object.entries(filters).filter(([, value]) => value))
  return params.size > 0 ? `?${params}` : ''
}

export const api = {
  session: () => request('GET', '/session'),
  login: async ({ username, password }) => {
    // 로그인 요청에도 CSRF 토큰이 필요하다. 세션을 물으면 쿠키가 온다
    await request('GET', '/session')
    return request('POST', '/login', new URLSearchParams({ username, password }))
  },
  logout: () => request('POST', '/logout'),
  changePassword: (passwords) => request('POST', '/account/password', passwords),
  users: (filters) => request('GET', `/users${queryString(filters)}`),
  createUser: (user) => request('POST', '/users', user),
  changeUser: ({ id, role, active, teamId }) => request('PUT', `/users/${id}`, { role, active, teamId }),
  resetPassword: ({ id, password }) => request('POST', `/users/${id}/password`, { password }),
  audit: ({ before, username }) => request('GET', `/audit?${new URLSearchParams({ ...(before && { before }), username })}`),
  teams: () => request('GET', '/teams'),
  createTeam: (team) => request('POST', '/teams', team),
  renameTeam: ({ id, name }) => request('PUT', `/teams/${id}`, { name }),
  connectTeam: ({ id, ...connection }) => request('PUT', `/teams/${id}/connection`, connection),
  setTeamAlert: ({ id, webhookUrl }) => request('PUT', `/teams/${id}/alert`, { webhookUrl }),
  testTeamAlert: (id) => request('POST', `/teams/${id}/alert/test`),
  tokens: () => request('GET', '/tokens'),
  issueToken: (name) => request('POST', '/tokens', { name }),
  revokeToken: (id) => request('DELETE', `/tokens/${id}`),
  health: () => request('GET', '/health/dependencies'),
  summary: () => request('GET', '/dashboard/summary'),
  checkAll: () => request('POST', '/checks/run'),
  queries: () => request('GET', '/queries'),
  query: (id) => request('GET', `/queries/${id}`),
  register: (query) => request('POST', '/queries', query),
  remove: (id) => request('DELETE', `/queries/${id}`),
  readSlowLog: (file) => request('POST', '/slow-log', file),
  saveSettings: ({ id, ...settings }) => request('PUT', `/queries/${id}/settings`, settings),
  mute: ({ id, days }) => request('PUT', `/queries/${id}/mute`, { days }),
  unmute: (id) => request('DELETE', `/queries/${id}/mute`),
  baseline: (id) => request('POST', `/queries/${id}/baseline`),
  check: (id) => request('POST', `/queries/${id}/check`),
  comparison: (id) => request('GET', `/queries/${id}/comparison`),
  history: (id) => request('GET', `/queries/${id}/history`),
  suggestions: (id) => request('GET', `/queries/${id}/suggestions`),
  generateSuggestions: (id) => request('POST', `/queries/${id}/suggestions`),
  llm: (id) => request('GET', `/queries/${id}/llm`),
  llmSwitch: () => request('GET', '/llm'),
  turnLlm: (enabled) => request('PUT', '/llm', { enabled }),
  diagnoses: () => request('GET', '/diagnoses'),
  diagnosis: (id) => request('GET', `/diagnoses/${id}`),
  diagnoseDatabase: () => request('POST', '/diagnoses/database'),
  diagnoseProject: (file) => request('POST', `/diagnoses/project?${new URLSearchParams({ name: file.name })}`, file),
  indexes: () => request('GET', '/schema/indexes'),
  indexUsage: () => request('GET', '/schema/index-usage'),
  verify: (suggestionId) => request('POST', `/suggestions/${suggestionId}/verify`),
  measureApplied: (suggestionId) => request('POST', `/suggestions/${suggestionId}/applied`),
  experiments: (kind) => request('GET', `/experiments?kind=${kind}`),
  tryDdl: (ddl) => request('POST', '/experiments/ddl', { ddl }),
  tryGrowth: (factor) => request('POST', '/experiments/growth', { factor }),
}
