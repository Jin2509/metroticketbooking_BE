#!/usr/bin/env bash
# Mở đường hầm công khai (Cloudflare quick tunnel) tới backend local để demo VNPay sandbox:
#   - VNPay gọi được IPN vào máy bạn
#   - trình duyệt trên điện thoại (Wi-Fi, 4G, emulator) đều quay về được trang return
# Script tự ghi VNPAY_RETURN_URL trong .env thành URL tunnel → khởi động (lại) backend SAU khi chạy script.
#   bash scripts/vnpay-tunnel.sh            # mặc định cổng 8080
#   PORT=8081 bash scripts/vnpay-tunnel.sh
# Cần cloudflared: brew install cloudflared (miễn phí, không cần tài khoản).
# Mỗi lần chạy URL đổi một lần: cập nhật IPN URL với VNPay nếu đã đăng ký URL cũ.
set -Eeuo pipefail
PORT="${PORT:-8080}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ENV_FILE="$ROOT/.env"

command -v cloudflared >/dev/null || { echo "Chưa có cloudflared. Cài: brew install cloudflared" >&2; exit 1; }
[ -f "$ENV_FILE" ] || { echo "Không thấy $ENV_FILE (copy từ .env.example)" >&2; exit 1; }

LOG="$(mktemp -t vnpay-tunnel)"
PID=""
trap '[ -n "$PID" ] && kill $PID 2>/dev/null; rm -f "$LOG"' EXIT

# Cloudflare giới hạn số quick tunnel tạo liên tiếp (lỗi 429): chờ rồi thử lại
URL=""
for attempt in 1 2 3 4 5; do
  : >"$LOG"
  cloudflared tunnel --no-autoupdate --url "http://localhost:$PORT" >"$LOG" 2>&1 &
  PID=$!
  for _ in $(seq 1 30); do
    URL="$(grep -Eo 'https://[a-z0-9-]+\.trycloudflare\.com' "$LOG" | head -n1 || true)"
    [ -n "$URL" ] && break 2
    kill -0 "$PID" 2>/dev/null || break
    sleep 1
  done
  kill "$PID" 2>/dev/null || true; PID=""
  if grep -q 'status 429' "$LOG"; then
    echo "Cloudflare đang giới hạn tạo tunnel (429), thử lại sau $((attempt * 30))s... (lần $attempt/5)" >&2
    sleep $((attempt * 30))
  else
    break
  fi
done
[ -n "$URL" ] || { echo "Không lấy được URL tunnel:" >&2; cat "$LOG" >&2; exit 1; }

# Ghi VNPAY_RETURN_URL vào .env (thêm dòng nếu chưa có), không đụng các biến khác
RETURN_URL="$URL/api/v1/payments/vnpay/return"
TMP="$(mktemp)"
if grep -q '^VNPAY_RETURN_URL=' "$ENV_FILE"; then
  awk -v v="VNPAY_RETURN_URL=$RETURN_URL" '/^VNPAY_RETURN_URL=/{print v; next} {print}' "$ENV_FILE" >"$TMP"
else
  { cat "$ENV_FILE"; echo; echo "VNPAY_RETURN_URL=$RETURN_URL"; } >"$TMP"
fi
cat "$TMP" >"$ENV_FILE" && rm -f "$TMP"

missing=""
for k in VNPAY_TMN_CODE VNPAY_HASH_SECRET; do
  v="$(grep -E "^$k=" "$ENV_FILE" | tail -n1 | cut -d= -f2-)"
  [ -n "$v" ] || missing="$missing $k"
done

cat <<MSG

  Tunnel đã mở: $URL
  Đã ghi vào .env: VNPAY_RETURN_URL=$RETURN_URL

  IPN URL (gửi/khai báo với VNPay):
    $URL/api/v1/payments/vnpay/ipn

  Tiếp theo:
    1. Khởi động (lại) backend để nhận URL mới:  ./mvnw spring-boot:run
    2. Kiểm tra: mở $URL/api/v1/payments/vnpay/ipn
       → {"RspCode":"97","Message":"Invalid signature"} là đúng (VNPay gọi tới được)
MSG
[ -z "$missing" ] || echo "    ⚠️  Chưa điền trong .env:$missing (lấy trong email đăng ký sandbox VNPay)"
cat <<MSG

  Giữ cửa sổ này mở trong lúc demo. Ctrl+C để đóng tunnel.

MSG
wait $PID
