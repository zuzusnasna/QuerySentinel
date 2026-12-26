// DB, 백엔드, 프론트를 한 번에 켠다. Windows에서는 start.cmd를 더블클릭하거나 IntelliJ 터미널에서 .\start.cmd
// 이미 켜져 있는 것은 건너뛴다. 끌 때는 Ctrl+C (DB 컨테이너는 계속 떠 있다).
import { spawn, spawnSync } from 'node:child_process'
import { existsSync, readFileSync, statSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
import { setTimeout as sleep } from 'node:timers/promises'
import { hasVolume, newEnv } from './env.mjs'

const root = import.meta.dirname
const frontend = join(root, 'frontend')
const windows = process.platform === 'win32'
const say = (text) => console.log(`\n[QuerySentinel] ${text}`)

function fail(text) {
  console.error(`\n[QuerySentinel] 멈췄습니다: ${text}`)
  process.exit(1)
}

/** Windows의 .cmd와 .bat은 cmd.exe를 거쳐야 실행된다 */
const script = (name, args) => (windows ? ['cmd.exe', ['/c', name, ...args]] : [name, args])

async function until(check, seconds) {
  for (const end = Date.now() + seconds * 1000; Date.now() < end; await sleep(2000)) {
    if (await check()) return true
  }
  return false
}

const responds = (url) => fetch(url, { signal: AbortSignal.timeout(3000) }).then((r) => r.ok, () => false)
const dockerReady = () => spawnSync('docker', ['info'], { stdio: 'ignore' }).status === 0

function databaseReady() {
  const { stdout } = spawnSync('docker', ['inspect', '--format', '{{.State.Health.Status}}', 'querysentinel-mysql'], { encoding: 'utf8' })
  return stdout.trim() === 'healthy'
}

async function startDocker() {
  if (spawnSync('docker', ['--version']).error) fail('docker 명령이 없습니다. Docker Desktop을 설치하세요.')
  if (dockerReady()) return
  const app = join(process.env.ProgramFiles ?? '', 'Docker', 'Docker', 'Docker Desktop.exe')
  if (!windows || !existsSync(app)) fail('Docker가 꺼져 있습니다. Docker를 켠 뒤 다시 실행하세요.')
  say('Docker Desktop을 켭니다. 1~2분 걸릴 수 있습니다.')
  spawn(app, { detached: true, stdio: 'ignore' }).unref()
  if (!(await until(dockerReady, 240))) fail('Docker가 켜지지 않습니다. Docker Desktop 창에 오류가 있는지 확인하세요.')
}

function volumeExists(name) {
  const { status, stdout } = spawnSync('docker', ['volume', 'ls', '-q'], { encoding: 'utf8' })
  if (status !== 0) fail('docker 볼륨 목록을 읽지 못했습니다.')
  return hasVolume(stdout, name, process.env.COMPOSE_PROJECT_NAME)
}

/** 이미 있는 .env는 건드리지 않는다 */
function createEnv() {
  const env = join(root, '.env')
  if (existsSync(env)) return
  const toolVolume = volumeExists('querysentinel_mysql_data')
  const sampleVolume = volumeExists('querysentinel_sandbox_mysql_data')
  writeFileSync(env, newEnv(readFileSync(join(root, '.env.example'), 'utf8'), { toolVolume, sampleVolume }), { flag: 'wx' })
  say('.env를 만들었습니다. 로그인 비밀번호는 .env의 QS_PASSWORD입니다.')
  if (toolVolume || sampleVolume) {
    say('기존 DB 볼륨이 있어 그 볼륨의 비밀번호는 .env.example 값을 그대로 넣었습니다. 볼륨을 만들 때 다른 값을 썼다면 .env를 그 값으로 고치세요.')
  }
}

async function startDatabase() {
  say('DB를 켭니다.')
  const { status } = spawnSync('docker', ['compose', '--env-file', join(root, '.env'), '-f', join(root, 'docker', 'docker-compose.yml'), 'up', '-d'], { stdio: 'inherit' })
  if (status !== 0) fail('DB 컨테이너를 켜지 못했습니다. 위 메시지를 확인하세요.')
  if (!(await until(databaseReady, 600))) fail('DB가 준비되지 않습니다. docker logs querysentinel-mysql 을 확인하세요.')
}

function installPackages() {
  const installed = join(frontend, 'node_modules', '.package-lock.json')
  if (existsSync(installed) && statSync(installed).mtimeMs >= statSync(join(frontend, 'package-lock.json')).mtimeMs) return
  say('프론트 패키지를 설치합니다.')
  const { status } = spawnSync(...script('npm', ['install']), { cwd: frontend, stdio: 'inherit' })
  if (status !== 0) fail('npm install이 실패했습니다. 위 메시지를 확인하세요.')
}

async function startBackend() {
  const url = 'http://localhost:8081/api/session'
  if (await responds(url)) return say('백엔드가 이미 켜져 있어 그대로 씁니다.')
  say('백엔드를 켭니다.')
  const [command, args] = windows ? script('.\\gradlew.bat', ['bootRun', '--console=plain']) : ['sh', ['gradlew', 'bootRun', '--console=plain']]
  const backend = spawn(command, args, { cwd: join(root, 'backend'), stdio: ['ignore', 'inherit', 'inherit'] })
  started = true
  let stopped = false
  backend.on('error', (error) => fail(error.message))
  backend.on('exit', () => {
    stopped = true
    if (!closing) say('백엔드가 꺼졌습니다. 위 로그를 확인하세요.')
  })
  const ready = await until(async () => stopped || (await responds(url)), 600)
  if (closing) process.exit(0)
  if (stopped || !ready) fail('백엔드가 켜지지 않았습니다. 위 로그를 확인하세요.')
}

async function startFrontend() {
  const url = 'http://localhost:5173'
  if (await responds(url)) return say(`프론트가 이미 켜져 있습니다: ${url}`)
  say(`모두 켜졌습니다. ${url} (끌 때는 Ctrl+C)`)
  started = true
  spawn(process.execPath, [join(frontend, 'node_modules', 'vite', 'bin', 'vite.js'), '--strictPort', '--open'], { cwd: frontend, stdio: 'inherit' })
}

// Ctrl+C는 백엔드와 프론트에도 전달된다. 켠 것이 있으면 정리하고 끝날 때까지 기다린다.
let closing = false
let started = false
process.on('SIGINT', () => {
  if (!started) process.exit(130)
  closing = true
})

await startDocker()
createEnv()
await startDatabase()
installPackages()
await startBackend()
await startFrontend()
