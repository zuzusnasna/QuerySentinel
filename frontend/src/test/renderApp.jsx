import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { vi } from 'vitest'
import App from '../App.jsx'

const HEALTH = { tool: 'UP', target: 'UP', sandbox: 'DOWN' }

export const session = (role, overrides) => ({ authenticated: true, username: 'kim', role, mustChangePassword: false, ...overrides })

/** routes: 'METHOD /path' → 응답 본문, 또는 [상태 코드, 본문]. 함수면 호출 때마다 평가한다. */
export function renderApp(path, routes) {
  const calls = []
  vi.stubGlobal('fetch', async (url, { method, body }) => {
    const key = `${method} ${url.replace('/api', '')}`
    calls.push([key, body instanceof URLSearchParams ? Object.fromEntries(body) : body instanceof Blob ? body : body && JSON.parse(body)])
    let result = { 'GET /session': session('ADMIN'), 'GET /health/dependencies': HEALTH, 'GET /queries/2/llm': { status: 'OFF', message: null }, 'GET /llm': { enabled: false, model: 'm', problem: null }, ...routes }[key]
    if (result === undefined) throw new Error(`unexpected call: ${key}`)
    if (typeof result === 'function') result = result()
    const [status, data] = Array.isArray(result) && typeof result[0] === 'number' ? result : [200, result]
    return new Response(status === 204 ? null : JSON.stringify(data), { status })
  })
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}><App /></MemoryRouter>
    </QueryClientProvider>,
  )
  return calls
}
