# 운영

명령은 저장소 루트에서 실행합니다. 아래의 값은 모두 `.env`에 넣습니다.

## HTTPS (`--profile tls`)

```powershell
docker compose -f docker/docker-compose.yml --env-file .env --profile tls up -d --build
```

Caddy가 HTTPS를 받아 app으로 넘깁니다. `tls` 프로필만 붙여도 app이 함께 뜹니다.

| 값 | 기본값 | 설명 |
|----|--------|------|
| `QS_DOMAIN` | `localhost` | 접속할 도메인 |
| `QS_TLS` | `internal` | `internal`(자체 서명, 브라우저 경고가 납니다), 이메일 주소(공인 인증서 자동 발급), `/certs/fullchain.pem /certs/privkey.pem`(가진 인증서) |
| `QS_CERT_DIR` | `./certs`(`docker/certs`) | 인증서 파일을 둔 폴더. 상대 경로는 `docker/` 기준 |
| `QS_TLS_BIND` | `127.0.0.1` | 다른 PC에서 접속하게 하려면 `0.0.0.0` |
| `QS_HTTP_PORT`, `QS_HTTPS_PORT` | `80`, `443` | 공인 인증서 자동 발급은 이 기본 포트가 외부에서 열려 있어야 합니다 |
| `QS_BASE_URL` | `http://localhost:8080` | `https://도메인`으로 바꿉니다. 알림 링크와 SSO 돌아오는 주소에 씁니다 |

`QS_BIND`는 비워 둡니다(app의 8080은 이 서버에서만 열립니다).

## 지표

`/actuator/metrics`는 OPERATOR로 로그인한 브라우저에서만 볼 수 있습니다. 로그인하지 않으면 401, 다른 역할은 403입니다.

| 이름 | 내용 |
|------|------|
| `querysentinel.jobs` | 기다리거나 도는 작업 수. `kind`(verification, experiment, llm), `status`(pending, running) |
| `querysentinel.measure` | 측정 횟수와 걸린 시간(차례를 기다린 시간 제외). `outcome`(success, failure). 서버를 다시 띄우면 0부터 셉니다 |
| `tasks.scheduled.execution`, `http.server.requests`, `jvm.*`, `hikaricp.*` | Spring Boot 기본 지표 |

예: `/actuator/metrics/querysentinel.jobs?tag=kind:llm`

### Prometheus로 수집

브라우저용 `/actuator/metrics`와 별개로 `/actuator/prometheus`가 있습니다. **기본은 닫혀 있고**, `.env`에 `QS_METRICS_TOKEN`(32자 이상, 예: `openssl rand -hex 32`)을 넣고 app을 다시 띄우면 그 토큰으로만 읽을 수 있습니다. 로그인 세션이나 점검용 API 토큰으로는 읽을 수 없고, 이 토큰으로는 지표 말고 아무것도 할 수 없습니다. 바꾸려면 값을 바꾸고 다시 띄웁니다.

```yaml
scrape_configs:
  - job_name: querysentinel
    scheme: https            # TLS 프록시 없이 같은 서버에서 읽으면 http, 대상은 localhost:8080
    metrics_path: /actuator/prometheus
    authorization:
      credentials_file: /etc/prometheus/querysentinel-token
    static_configs:
      - targets: ["도메인"]
```

토큰은 HTTPS나 같은 서버 안에서만 보냅니다. 이름은 `querysentinel_jobs`, `querysentinel_measure_seconds`처럼 바뀝니다.

## 백업과 복구 (도구 DB)

`sh`가 필요합니다. Windows에서는 Git Bash에서 실행합니다.

```sh
sh docker/backup.sh                          # backups/querysentinel-날짜-시각.sql.gz
sh docker/restore.sh --check backups/파일.sql.gz   # 임시 DB에 넣어 테이블별 행 수 확인. 원본은 그대로
```

실제 복구는 도구 DB를 지우고 백업 내용으로 바꿉니다. 먼저 app(또는 직접 띄운 백엔드)을 끕니다. 켜져 있으면 복구를 거부합니다. 지우기 전에 지금 상태를 `backups/before-restore/`에 자동으로 저장합니다. 지금 DB가 깨져 저장이 안 될 때만 `QS_SKIP_SAFETY_BACKUP=1`을 줍니다.

```sh
docker compose -f docker/docker-compose.yml --env-file .env --profile app stop app
sh docker/restore.sh --yes backups/파일.sql.gz
docker compose -f docker/docker-compose.yml --env-file .env --profile app start app
```

- 프로젝트 이름을 바꿔 띄웠다면 `COMPOSE_PROJECT_NAME`을 같이 줍니다.
- 백업에는 비밀번호 해시와 저장한 쿼리가 들어 있으니 접근을 제한하고, 다른 장비에 옮겨 둡니다.
- `QS_SECRET_KEY`는 백업에 없습니다. 따로 보관해야 팀 DB 연결을 복구할 수 있습니다.
- 예약 실행과 오래된 백업 삭제는 하지 않습니다. 서버의 cron 등에 맡깁니다.

### 업그레이드 전 백업과 되돌리기

새 버전은 뜨면서 도구 DB 스키마를 바꾸고, 거꾸로 돌리는 스크립트는 없습니다. 되돌리려면 **업그레이드 전 백업 + 이전 버전의 app**이 모두 필요합니다. 되돌리면 백업 뒤에 쌓인 데이터는 사라집니다.

업그레이드하기 전에(새 코드를 받기 전에) 지금 이미지에 이름을 하나 더 붙이고 백업합니다.

```sh
docker tag querysentinel querysentinel:before-upgrade
sh docker/backup.sh
docker compose -f docker/docker-compose.yml --env-file .env --profile app up -d --build
```

되돌릴 때는 app을 멈추고 복구한 뒤 이전 이미지로 띄웁니다. `.env`에 `QS_IMAGE=querysentinel:before-upgrade`를 넣고 `--build` 없이 띄웁니다. `--build`를 붙이면 그 이름에 새 코드가 덮어써집니다.

```sh
docker compose -f docker/docker-compose.yml --env-file .env --profile app stop app
sh docker/restore.sh --yes backups/업그레이드-전-백업.sql.gz
docker compose -f docker/docker-compose.yml --env-file .env --profile app up -d --no-build app
```

`node start.mjs`나 IDE로 띄운다면 이미지 대신 이전 커밋으로 돌아갑니다(`git log`로 확인해 `git switch --detach 커밋`). 백엔드를 끈 상태에서 같은 `restore.sh`를 씁니다.

### 콜드 백업 (볼륨 통째)

DB를 멈추고 데이터 폴더를 그대로 묶습니다. SQL 덤프와 달리 root를 포함한 DB 계정과 비밀번호까지 그 시점으로 돌아가므로, 복원한 뒤에는 `.env`도 그때 값이어야 합니다. 같은 MySQL 버전(8.4)으로만 복원합니다. 파일에는 인증서 개인 키와 모든 데이터가 들어 있습니다.

아래는 PowerShell과 Linux 셸에서 그대로 됩니다. Git Bash에서는 `docker run` 앞에 `MSYS_NO_PATHCONV=1`을 붙입니다. 볼륨 이름은 `docker volume ls`로 확인합니다(기본 `docker_querysentinel_mysql_data`).

```sh
docker compose -f docker/docker-compose.yml --env-file .env --profile app stop app mysql
docker run --rm -v docker_querysentinel_mysql_data:/data:ro -v "${PWD}/backups:/backup" mysql:8.4 tar -czf /backup/tool-db-volume.tar.gz -C /data .
docker compose -f docker/docker-compose.yml --env-file .env up -d mysql
```

`backups` 폴더는 미리 만듭니다. 복원은 **지금 볼륨의 내용을 지우고** 묶음을 풉니다. 먼저 app과 mysql을 멈추고, 지금 상태도 위 방법으로 다른 이름에 백업해 두세요. 파일이 손상됐으면 지우기 전에 멈춥니다.

```sh
docker compose -f docker/docker-compose.yml --env-file .env --profile app stop app mysql
docker run --rm -v docker_querysentinel_mysql_data:/data -v "${PWD}/backups:/backup:ro" mysql:8.4 sh -c 'tar -tzf /backup/tool-db-volume.tar.gz >/dev/null && find /data -mindepth 1 -delete && tar -xzpf /backup/tool-db-volume.tar.gz -C /data'
docker compose -f docker/docker-compose.yml --env-file .env up -d mysql
```

그 뒤 app을 백업 때와 같은(또는 더 새) 버전으로 띄웁니다.

### root 비밀번호가 맞지 않을 때

`backup.sh`나 `restore.sh`가 `Access denied for user 'root'`로 멈추면, `.env`의 `MYSQL_ROOT_PASSWORD`가 도구 DB 볼륨을 처음 만들 때의 값과 다른 것입니다. MySQL은 비밀번호를 볼륨에 저장하므로 `.env`를 고쳐도 바뀌지 않습니다. 컨테이너가 healthy여도 그럴 수 있습니다.

`down -v`는 쓰지 마세요. 저장한 데이터가 모두 지워집니다.

**처음 값을 알 때:** `.env`를 그 값으로 고치고 컨테이너만 다시 만듭니다. 데이터는 볼륨에 남습니다.

```sh
docker compose -f docker/docker-compose.yml --env-file .env up -d mysql
```

**처음 값을 모를 때:** MySQL의 [root 비밀번호 재설정 절차](https://dev.mysql.com/doc/refman/8.4/en/resetting-permissions.html)(`--init-file`)로 `.env`의 값에 맞춥니다. 이 서버의 docker를 쓸 수 있는 사람이 DB를 잠시 멈추고 하는 작업입니다.

1. 저장소 밖에 `reset.sql`을 만듭니다. 비밀번호는 `.env`의 값입니다.

   ```sql
   ALTER USER IF EXISTS 'root'@'localhost' IDENTIFIED BY '새 root 비밀번호';
   ALTER USER IF EXISTS 'root'@'%' IDENTIFIED BY '새 root 비밀번호';
   ```

   앱 계정(`qs_app`)의 비밀번호도 다르면 `ALTER USER 'qs_app'@'%' IDENTIFIED BY '...';`를 더합니다. Linux에서는 컨테이너가 읽을 수 있게 `chmod 644`를 합니다.

2. DB를 멈추고, 같은 볼륨으로 이 파일을 실행하는 컨테이너를 띄웁니다.

   ```sh
   docker compose -f docker/docker-compose.yml --env-file .env stop mysql
   docker compose -f docker/docker-compose.yml --env-file .env run -d --rm --name qs-reset -v /경로/reset.sql:/reset.sql:ro mysql --init-file=/reset.sql
   docker logs -f qs-reset    # "ready for connections ... port: 3306"이 보이면 Ctrl+C
   ```

3. 임시 컨테이너를 멈추고 DB를 다시 켠 뒤, `reset.sql`을 지우고 백업해 봅니다.

   ```sh
   docker stop qs-reset
   docker compose -f docker/docker-compose.yml --env-file .env up -d mysql
   sh docker/backup.sh
   ```

## 이미지

`.github/workflows/image.yml`은 이미지가 빌드되는지만 확인하고 게시하지 않습니다. 레지스트리를 정하면 `QS_IMAGE`에 이미지 이름을 넣습니다.

Ollama와 Caddy 이미지는 `docker/docker-compose.yml`에 버전을 고정했습니다. 올릴 때는 태그를 바꿉니다.

## 커버리지

`cd backend; .\gradlew.bat test`를 실행하면 `backend/build/reports/jacoco/test/html/index.html`에 리포트가 남습니다.
