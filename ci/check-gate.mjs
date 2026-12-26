// CI에서 QuerySentinel의 전체 점검을 실행하고, 회귀가 있으면 빌드를 실패시킨다. Node 18 이상, 의존성 없음.
//   QS_URL=https://qs.example.com QS_API_TOKEN=qs_... node ci/check-gate.mjs
// QS_FAIL_ON=WARN이면 경고도 실패로 본다. QS_TIMEOUT_SECONDS는 점검을 기다리는 시간(기본 1800).
// 다른 점검이 돌고 있으면(409) QS_RETRY_SECONDS(기본 30) 간격으로 5번까지 다시 한다.
// 종료 코드: 0 통과, 1 회귀 있음, 2 점검하지 못함(설정·연결·토큰 문제, 점검할 쿼리 없음)
import http from 'node:http'
import https from 'node:https'

// 쿼리 이름과 오류 원문의 줄바꿈이 CI의 로그 명령(::error:: 등)으로 읽히지 않게 한 줄로 만든다
const line = (text) => String(text).replace(/[\u0000-\u001f\u007f\u2028\u2029]+/g, ' ')

function stop(text) {
  console.error(`점검하지 못했습니다: ${line(text)}`)
  process.exit(2)
}

const { QS_URL, QS_FAIL_ON = 'FAIL', QS_TIMEOUT_SECONDS = '1800', QS_RETRY_SECONDS = '30' } = process.env
// 비밀 값을 붙여 넣을 때 끝에 줄바꿈이 따라오기 쉽다
const QS_API_TOKEN = process.env.QS_API_TOKEN?.trim()
const RETRIES = 5
if (!QS_URL || !QS_API_TOKEN) stop('QS_URL과 QS_API_TOKEN을 정하세요.')
const failOn = QS_FAIL_ON.toUpperCase()
if (!QS_API_TOKEN.startsWith('qs_')) stop('QS_API_TOKEN은 qs_로 시작하는 API 토큰이어야 합니다.')
if (failOn !== 'FAIL' && failOn !== 'WARN') stop('QS_FAIL_ON은 FAIL이나 WARN이어야 합니다.')

// fetch는 응답 헤더를 5분만 기다린다. 전체 점검은 더 걸릴 수 있어 http로 보낸다. 리다이렉트를 따라가지 않아 토큰이 다른 곳에 가지 않는다
function post(url) {
  const client = url.protocol === 'https:' ? https : http
  return new Promise((resolve, reject) => {
    const request = client.request(url, {
      method: 'POST',
      headers: { Authorization: `Bearer ${QS_API_TOKEN}`, 'Content-Length': 0 },
      signal: AbortSignal.timeout(Number(QS_TIMEOUT_SECONDS) * 1000),
    }, (response) => {
      let body = ''
      response.setEncoding('utf8')
      response.on('data', (chunk) => (body += chunk))
      response.on('end', () => resolve({ status: response.statusCode, headers: response.headers, body }))
      response.on('error', reject)
    })
    request.on('error', reject)
    request.end()
  })
}

let checks
let unchecked
try {
  const url = new URL(`${QS_URL.replace(/\/+$/, '')}/api/checks/run`)
  if (url.protocol === 'http:' && !['localhost', '127.0.0.1', '[::1]'].includes(url.hostname)) {
    console.warn('경고: https가 아니어서 토큰이 암호화되지 않고 전송됩니다.')
  }
  let response = await post(url)
  for (let attempt = 1; response.status === 409 && attempt <= RETRIES; attempt++) {
    console.log(`다른 점검이 진행 중입니다. ${QS_RETRY_SECONDS}초 뒤에 다시 합니다 (${attempt}/${RETRIES}).`)
    await new Promise((done) => setTimeout(done, Number(QS_RETRY_SECONDS) * 1000))
    response = await post(url)
  }
  const { status, headers, body } = response
  if (status !== 200) {
    let detail
    try {
      detail = JSON.parse(body).detail
    } catch {
      // 프록시가 돌려준 HTML 같은 응답은 상태 코드만 알린다
    }
    stop(`HTTP ${status}${detail ? ` ${detail}` : ''}`)
  }
  checks = JSON.parse(body)
  unchecked = Number(headers['x-unchecked-queries'] ?? 0)
} catch (error) {
  stop(error.name === 'AbortError' ? `${QS_TIMEOUT_SECONDS}초 안에 끝나지 않았습니다.` : error.message)
}

if (!Array.isArray(checks) || checks.length === 0) stop('점검한 쿼리가 없습니다. 쿼리를 등록하고 기준을 먼저 측정하세요.')

const bad = failOn === 'WARN' ? ['WARN', 'FAIL'] : ['FAIL']
for (const { status, queryId, queryName, reasons } of checks) {
  console.log(`${status.padEnd(4)} #${queryId} ${line(queryName ?? '')}`)
  if (status !== 'OK') for (const reason of reasons) console.log(`       - ${line(reason)}`)
}
const failed = checks.filter((check) => bad.includes(check.status)).length
console.log(`\n${checks.length}개 점검, ${failed}개 회귀 (${failOn} 이상이면 실패)`)
if (unchecked > 0) console.warn(`경고: 기준이 없어 점검하지 않은 쿼리 ${unchecked}개가 있습니다.`)
process.exitCode = failed > 0 ? 1 : 0
