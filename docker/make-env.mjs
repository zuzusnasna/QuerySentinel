// start.cmd가 Node 컨테이너에서 실행한다: .env가 없을 때 만들고 처음 로그인 비밀번호를 한 번 보여준다.
import { readFileSync, writeFileSync } from 'node:fs'
import { newEnv } from '../env.mjs'

const [toolVolume, sampleVolume] = process.argv.slice(2).map((flag) => flag === '1')
const env = newEnv(readFileSync('.env.example', 'utf8'), { toolVolume, sampleVolume })
writeFileSync('.env', env, { flag: 'wx' })
console.log(toolVolume
  ? '.env를 만들었습니다. 기존 DB가 있어 비밀번호는 예시 값입니다. 그 DB를 만들 때 쓴 값으로 .env를 고치세요.'
  : `.env를 만들었습니다. 로그인: admin / ${env.match(/^QS_PASSWORD=(.*)$/m)[1]}`)
