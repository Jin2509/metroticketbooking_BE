#!/usr/bin/env bash
# Mở đường hầm công khai tới backend đang chạy trên máy để SePay gọi được webhook.
#   bash scripts/sepay-tunnel.sh            # mặc định cổng 8080
#   PORT=8081 bash scripts/sepay-tunnel.sh
# Cần cloudflared: brew install cloudflared (miễn phí, không cần tài khoản).
# Mỗi lần chạy URL đổi một lần: dán URL webhook mới vào my.sepay.vn > Webhooks.
set -Eeuo pipefail
PORT="${PORT:-8080}"

command -v cloudflared >/dev/null || { echo "Chưa có cloudflared. Cài: brew install cloudflared" >&2; exit 1; }
curl -sS -o /dev/null "http://localhost:$PORT/actuator/health" \
  || { echo "Backend chưa chạy ở cổng $PORT (chạy ./mvnw spring-boot:run trước)" >&2; exit 1; }

LOG="$(mktemp -t sepay-tunnel)"
cloudflared tunnel --no-autoupdate --url "http://localhost:$PORT" >"$LOG" 2>&1 &
PID=$!
trap 'kill $PID 2>/dev/null; rm -f "$LOG"' EXIT

URL=""
for _ in $(seq 1 30); do
  URL="$(grep -Eo 'https://[a-z0-9-]+\.trycloudflare\.com' "$LOG" | head -n1 || true)"
  [ -n "$URL" ] && break
  sleep 1
done
[ -n "$URL" ] || { echo "Không lấy được URL tunnel:" >&2; cat "$LOG" >&2; exit 1; }

cat <<MSG

  Tunnel đã mở: $URL

  Cấu hình trên https://my.sepay.vn > Tích hợp Webhooks > Thêm webhook:
    - Gọi đến URL     : $URL/api/v1/payments/sepay/webhook
    - Sự kiện         : Có tiền vào
    - Tài khoản       : đúng SEPAY_ACCOUNT_NUMBER trong .env
    - Xác thực        : API Key = giá trị SEPAY_WEBHOOK_API_KEY trong .env
    - Bỏ qua nếu không có code thanh toán: Không
  Và ở Cấu hình công ty > Cấu trúc mã thanh toán: tiền tố "${SEPAY_CODE_PREFIX:-MTQ}", 8 ký tự chữ/số.

  Thử webhook: bấm "Gửi thử" trên SePay, log backend sẽ có dòng "Webhook SePay ... → UNMATCHED".
  Giữ cửa sổ này mở trong lúc demo. Ctrl+C để đóng tunnel.

MSG
wait $PID
