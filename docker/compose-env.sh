# backup.sh와 restore.sh가 함께 쓴다. COMPOSE_PROJECT_NAME, COMPOSE_FILE, COMPOSE_ENV_FILES를 주면 그것을 따른다.
root=$(cd "$(dirname "$0")/.." && pwd)
export COMPOSE_FILE="${COMPOSE_FILE:-$root/docker/docker-compose.yml}"
# compose 파일이 docker/에 있어, 루트의 .env는 알려 줘야 읽는다
if [ -z "${COMPOSE_ENV_FILES:-}" ] && [ -f "$root/.env" ]; then
	export COMPOSE_ENV_FILES="$root/.env"
fi

# 다른 계정으로 돌아가지 않는다. root로 접속되지 않으면 이유와 고치는 곳만 알리고 멈춘다
require_root() {
	if ! error=$(docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot -e "SELECT 1"' 2>&1 >/dev/null); then
		printf '%s\n' "$error" >&2
		case $error in *"Access denied"*) cat >&2 <<'MESSAGE'

MySQL root 비밀번호가 맞지 않습니다. mysql 컨테이너의 MYSQL_ROOT_PASSWORD(.env에서 옵니다)가
도구 DB 볼륨을 처음 만들 때의 값과 다릅니다. .env만 바꿔서는 DB의 비밀번호가 바뀌지 않습니다.
고치는 방법: docs/operations.md의 "root 비밀번호가 맞지 않을 때"
MESSAGE
		esac
		exit 1
	fi
}
