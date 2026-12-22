/** 서버가 준 오류 설명(detail)을 메시지로 담아 던진다. */
async function request(method, path, body) {
  let response
  try {
    response = await fetch(`/api${path}`, {
      method,
      headers: body === undefined ? undefined : { 'Content-Type': 'application/json' },
      body: body === undefined ? undefined : JSON.stringify(body),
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
    throw new Error(data?.detail ?? `백엔드가 응답하지 않습니다 (HTTP ${response.status}).`)
  }
  return data
}

export const api = {
  health: () => request('GET', '/health/dependencies'),
  summary: () => request('GET', '/dashboard/summary'),
  checkAll: () => request('POST', '/checks/run'),
  queries: () => request('GET', '/queries'),
  query: (id) => request('GET', `/queries/${id}`),
  register: (query) => request('POST', '/queries', query),
  remove: (id) => request('DELETE', `/queries/${id}`),
  baseline: (id) => request('POST', `/queries/${id}/baseline`),
  check: (id) => request('POST', `/queries/${id}/check`),
  comparison: (id) => request('GET', `/queries/${id}/comparison`),
  history: (id) => request('GET', `/queries/${id}/history`),
  suggestions: (id) => request('GET', `/queries/${id}/suggestions`),
  generateSuggestions: (id) => request('POST', `/queries/${id}/suggestions`),
  indexes: () => request('GET', '/schema/indexes'),
  verify: (suggestionId) => request('POST', `/suggestions/${suggestionId}/verify`),
}
