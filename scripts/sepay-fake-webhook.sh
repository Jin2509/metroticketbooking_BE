#!/usr/bin/env bash
# DỰ PHÒNG KHI DEMO: giả lập SePay báo "có tiền vào" cho một đơn, gửi thẳng tới backend trên máy.
# Dùng khi mạng/ngân hàng chậm hoặc chưa cấu hình tunnel. Không có tiền thật nào được chuyển.
#   bash scripts/sepay-fake-webhook.sh <MÃ_ĐƠN> <SỐ_TIỀN>
#   vd: bash scripts/sepay-fake-webhook.sh MTQ7K2P9QXA 7000
# Mã đơn và số tiền xem trên màn QR của app. Backend ghi giao dịch này vào bảng sepay_transactions
# như một giao dịch thật, nên chỉ dùng với DB demo/dev.
set -Eeuo pipefail
cd "$(dirname "$0")/.."

CODE="${1:?Thiếu mã đơn (vd MTQ7K2P9QXA)}"
AMOUNT="${2:?Thiếu số tiền (vd 7000)}"
BASE="${BASE_URL:-http://localhost:8080}"

env_get() { grep -E "^$1=" .env | tail -n1 | cut -d= -f2- | tr -d '\r' | sed -e 's/^"//' -e 's/"$//'; }
KEY="$(env_get SEPAY_WEBHOOK_API_KEY)"
ACC="$(env_get SEPAY_ACCOUNT_NUMBER)"
BANK="$(env_get SEPAY_BANK)"
[ -n "$KEY" ] && [ -n "$ACC" ] || { echo "Thiếu SEPAY_WEBHOOK_API_KEY / SEPAY_ACCOUNT_NUMBER trong .env" >&2; exit 1; }

ID="$(date +%s)$RANDOM"
NOW="$(date '+%Y-%m-%d %H:%M:%S')"
BODY=$(cat <<JSON
{"id":$ID,"gateway":"${BANK:-MBBank}","transactionDate":"$NOW","accountNumber":"$ACC","subAccount":null,
 "code":"$CODE","content":"$CODE","transferType":"in","transferAmount":$AMOUNT,"accumulated":0,
 "referenceCode":"DEMO$ID","description":"DEMO $CODE"}
JSON
)
echo "Gửi webhook giả cho đơn $CODE ($AMOUNT đ) tới $BASE ..."
curl -sS -w '\nHTTP %{http_code}\n' -X POST "$BASE/api/v1/payments/sepay/webhook" \
  -H "Content-Type: application/json" -H "Authorization: Apikey $KEY" --data "$BODY"
echo "Xem log backend: dòng 'Webhook SePay ... → MATCHED' là đơn đã được ghi nhận PAID."
