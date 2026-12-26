// start.mjs와 docker/make-env.mjs가 .env를 처음 만들 때 .env.example의 자리표시 값을 난수로 채운다.
import { randomBytes } from 'node:crypto'

const random = () => randomBytes(24).toString('hex')

/**
 * `docker volume ls -q` 출력에 이 저장소의 compose 볼륨이 있는지 본다. 이름 일부만 같은 다른 프로젝트의 볼륨은 세지 않는다.
 * 프로젝트 이름의 기본값은 compose 파일이 있는 폴더 이름이다.
 */
export function hasVolume(list, name, project = 'docker') {
  return list.split(/\r?\n/).includes(`${project}_${name}`)
}

/**
 * DB 계정은 볼륨을 처음 만들 때의 비밀번호로 남는다. 볼륨이 이미 있으면 그 볼륨의 비밀번호는 예시 값 그대로 둔다.
 * admin 계정도 도구 DB 볼륨에 남아 있어 QS_PASSWORD를 새로 만들지 않는다.
 */
export function newEnv(example, { toolVolume, sampleVolume }) {
  const keys = [
    ...(toolVolume ? [] : ['QS_PASSWORD', 'MYSQL_ROOT_PASSWORD', 'MYSQL_PASSWORD']),
    ...(sampleVolume ? [] : ['SANDBOX_MYSQL_ROOT_PASSWORD', 'SANDBOX_MYSQL_PASSWORD', 'TARGET_MYSQL_PASSWORD']),
  ]
  return keys
    .reduce((env, key) => env.replace(new RegExp(`^${key}=change_me\\w*`, 'm'), `${key}=${random()}`), example)
    .replace(/^#QS_SECRET_KEY=/m, `QS_SECRET_KEY=${random()}`)
}
