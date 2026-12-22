// 샘플 쿼리를 등록하고 기준을 측정한다. 백엔드가 떠 있어야 한다.
// 사용법: node sample-app/register-queries.mjs [http://localhost:8081]
import { readFile } from 'node:fs/promises'

const api = `${process.argv[2] ?? 'http://localhost:8081'}/api`

async function post(path, body) {
  const response = await fetch(api + path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: body && JSON.stringify(body),
  })
  const data = await response.json()
  if (!response.ok) throw Object.assign(new Error(data.detail), { status: response.status })
  return data
}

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
