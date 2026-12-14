#!/usr/bin/env bash
# Chạy trên VPS (workflow Deploy gọi qua SSH):
#   printf '%s\n' "$GHCR_TOKEN" | bash deploy.sh <image> <ghcr-user>
# Kéo image mới, khởi động lại backend, chờ healthy. Nếu không healthy thì quay về image trước đó.
set -Eeuo pipefail

NEW_IMAGE="${1:?Thiếu image}"
GHCR_USER="${2:?Thiếu user GHCR}"
HEALTH_TIMEOUT="${HEALTH_TIMEOUT:-300}" # giây; app chạy Flyway nên khởi động khá lâu

cd "$(dirname "$0")"
[ -f .env ] || { echo "Thiếu $(pwd)/.env: tạo file này với cấu hình production trước khi deploy" >&2; exit 1; }

STATE_FILE=.deployed-image
PREV_IMAGE="$(cat "$STATE_FILE" 2>/dev/null || true)"

compose() { BACKEND_IMAGE="$1" docker compose -f docker-compose.prod.yml "${@:2}"; }

# Đăng nhập GHCR bằng token đọc từ stdin, luôn logout khi thoát
read -r GHCR_TOKEN
printf '%s' "$GHCR_TOKEN" | docker login ghcr.io -u "$GHCR_USER" --password-stdin >/dev/null
unset GHCR_TOKEN
trap 'docker logout ghcr.io >/dev/null 2>&1 || true' EXIT

wait_healthy() {
  local cid status deadline=$((SECONDS + HEALTH_TIMEOUT))
  cid="$(compose "$1" ps -q backend)"
  [ -n "$cid" ] || return 1
  while (( SECONDS < deadline )); do
    status="$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$cid" 2>/dev/null || echo missing)"
    case "$status" in
      healthy) return 0 ;;
      exited|dead|missing) return 1 ;;
    esac
    sleep 5
  done
  return 1
}

echo "==> Kéo image $NEW_IMAGE"
compose "$NEW_IMAGE" pull --quiet

echo "==> Khởi động backend"
compose "$NEW_IMAGE" up -d --remove-orphans

if wait_healthy "$NEW_IMAGE"; then
  echo "$NEW_IMAGE" > "$STATE_FILE"
  echo "==> Deploy thành công: $NEW_IMAGE"
  docker image prune -f --filter "until=168h" >/dev/null || true
  exit 0
fi

echo "!! Backend không healthy sau ${HEALTH_TIMEOUT}s. Log gần nhất:" >&2
compose "$NEW_IMAGE" logs --tail 200 backend >&2 || true

if [ -n "$PREV_IMAGE" ] && [ "$PREV_IMAGE" != "$NEW_IMAGE" ]; then
  echo "==> Rollback về $PREV_IMAGE" >&2
  compose "$PREV_IMAGE" up -d --remove-orphans
  if wait_healthy "$PREV_IMAGE"; then
    echo "==> Đã rollback, bản cũ đang chạy" >&2
  else
    echo "!! Rollback cũng không healthy, cần xử lý tay" >&2
  fi
fi
exit 1
