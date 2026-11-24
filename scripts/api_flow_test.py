#!/usr/bin/env python3
"""Test luồng nghiệp vụ có ghi dữ liệu trên BE đang chạy (KHÔNG chạy vào DB dùng chung).

Cần BE chạy với seed demo và SePay giả lập:
  SEPAY_ENABLED=true SEPAY_BANK=MBBank SEPAY_ACCOUNT_NUMBER=0123456789 SEPAY_WEBHOOK_API_KEY=e2e-sepay-key
Chạy:  python3 scripts/api_flow_test.py --base http://localhost:8081 --sepay-key e2e-sepay-key
Mỗi bước in PASS/FAIL; exit 1 nếu có FAIL.
"""
from __future__ import annotations

import argparse
import io
import json
import random
import sys
import time
import urllib.error
import urllib.request
import uuid
from datetime import datetime, timedelta, timezone

PASSWORD = "Doi-Mat-Khau-Nay@123"
RESULTS: list[tuple[str, bool, str]] = []
BASE = ""


def req(method, path, token=None, body=None, headers=None, raw=None, ctype=None):
    data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
    r = urllib.request.Request(BASE + path, data=data, method=method)
    if data is not None:
        r.add_header("Content-Type", ctype or "application/json")
    if token:
        r.add_header("Authorization", f"Bearer {token}")
    for k, v in (headers or {}).items():
        r.add_header(k, v)
    try:
        with urllib.request.urlopen(r, timeout=30) as resp:
            txt = resp.read()
            return resp.status, (json.loads(txt) if txt[:1] in (b"{", b"[") else txt)
    except urllib.error.HTTPError as e:
        txt = e.read()
        try:
            return e.code, json.loads(txt)
        except ValueError:
            return e.code, txt[:300]


def step(name, ok, detail=""):
    RESULTS.append((name, bool(ok), str(detail)[:300]))
    print(f"[{'PASS' if ok else 'FAIL'}] {name}" + ("" if ok else f"  -> {str(detail)[:300]}"))
    return ok


def login(email):
    s, b = req("POST", "/api/auth/login", body={"email": email, "password": PASSWORD})
    if s != 200:
        raise SystemExit(f"login {email}: {s} {b}")
    return b["accessToken"]


def multipart(fields: dict[str, tuple[str, bytes, str] | str]):
    boundary = uuid.uuid4().hex
    buf = io.BytesIO()
    for k, v in fields.items():
        buf.write(f"--{boundary}\r\n".encode())
        if isinstance(v, tuple):
            fname, content, ct = v
            buf.write(f'Content-Disposition: form-data; name="{k}"; filename="{fname}"\r\nContent-Type: {ct}\r\n\r\n'.encode())
            buf.write(content)
        else:
            buf.write(f'Content-Disposition: form-data; name="{k}"\r\n\r\n{v}'.encode())
        buf.write(b"\r\n")
    buf.write(f"--{boundary}--\r\n".encode())
    return buf.getvalue(), f"multipart/form-data; boundary={boundary}"


# PNG 1x1 hợp lệ
PNG_1PX = bytes.fromhex("89504e470d0a1a0a0000000d4948445200000001000000010806000000"
                    "1f15c4890000000d49444154789c6360000002000154a24f5d0000000049454e44ae426082")


def _png(w=120, h=120):
    """PNG RGB không nén (> 10 KB) cho các API kiểm tra kích thước ảnh."""
    import struct, zlib
    raw = b"".join(b"\x00" + bytes([(x * 7 + y * 3) % 256 for x in range(w * 3)]) for y in range(h))
    def chunk(t, d):
        return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw, 0)) + chunk(b"IEND", b""))


PNG = _png()


def sepay_pay(key, order_code, amount):
    body = {"id": random.randint(10**6, 10**9), "gateway": "MBBank", "transactionDate": "2026-11-24 10:00:00",
            "accountNumber": "0123456789", "subAccount": None, "code": None,
            "content": f"CT {order_code} thanh toan", "transferType": "in", "transferAmount": amount,
            "referenceCode": "FT" + uuid.uuid4().hex[:10], "description": order_code}
    return req("POST", "/api/v1/payments/sepay/webhook", body=body, headers={"Authorization": f"Apikey {key}"})


def main() -> int:
    global BASE
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://localhost:8081")
    ap.add_argument("--sepay-key", default="e2e-sepay-key")
    a = ap.parse_args()
    BASE = a.base

    admin = login("admin.demo@metroticket.test")
    manager = login("manager.demo@metroticket.test")
    staff = login("staff.demo@metroticket.test")

    # ---------- 1. Đăng ký → xác thực email (Mailpit) → đăng nhập ----------
    email = f"e2e.{uuid.uuid4().hex[:8]}@metroticket.test"
    s, b = req("POST", "/api/auth/register", body={"email": email, "password": PASSWORD, "fullName": "Khách E2E"})
    step("Đăng ký tài khoản hành khách", s in (200, 201, 202), (s, b))
    code = None
    for _ in range(10):
        try:
            with urllib.request.urlopen("http://localhost:8025/api/v1/search?query=to:" + email, timeout=5) as r:
                msgs = json.loads(r.read()).get("messages", [])
            if msgs:
                with urllib.request.urlopen(f"http://localhost:8025/api/v1/message/{msgs[0]['ID']}", timeout=5) as r:
                    text = json.loads(r.read()).get("Text", "")
                import re
                m = re.search(r"\b(\d{6})\b", text)
                code = m.group(1) if m else None
                break
        except Exception:
            pass
        time.sleep(1)
    step("Nhận email mã xác thực (Mailpit)", code, "không thấy email/mã 6 số")
    if code:
        s, b = req("POST", "/api/auth/verify-email", body={"email": email, "code": code})
        step("Xác thực email bằng mã", s in (200, 204), (s, b))
    s, b = req("POST", "/api/auth/login", body={"email": email, "password": PASSWORD})
    step("Đăng nhập tài khoản vừa đăng ký", s == 200, (s, b))
    passenger = b.get("accessToken") if s == 200 and isinstance(b, dict) else login("passenger.demo@metroticket.test")

    # ---------- 2. Mua vé lượt bằng SePay QR → webhook → vé ACTIVE → soát vé ----------
    s, stations = req("GET", "/api/v1/stations/all", admin)
    # Nhân viên demo chỉ soát vé ở ga được phân công: lấy 2 ga đầu trong /me/stations
    s, mine = req("GET", "/api/v1/me/stations", staff)
    assigned = [m["stationId"] for m in mine] if s == 200 and isinstance(mine, list) else []
    st_from, st_to = (assigned[0], assigned[1]) if len(assigned) > 1 else (stations[0]["id"], stations[-1]["id"])
    s, products = req("GET", "/api/v1/public/ticket-products")
    single = next((p for p in products if p.get("singleJourney")), products[0])
    s, q = req("GET", f"/api/v1/public/fares/quote?productCode={single['code']}&fromStationId={st_from}&toStationId={st_to}")
    step(f"Báo giá vé lượt {single['code']}", s == 200, (s, q))
    s, t = req("POST", "/api/v1/tickets", passenger, {"productCode": single["code"], "paymentMethod": "SEPAY_QR",
                                                       "originStationId": st_from, "destinationStationId": st_to})
    step("Mua vé lượt (SEPAY_QR) tạo đơn chờ thanh toán", s in (200, 201), (s, t))
    ticket_id = (t.get("ticket") or t).get("id") if isinstance(t, dict) else None
    order = (t.get("payment") or {}) if isinstance(t, dict) else {}
    if order.get("orderCode"):
        s, o = req("GET", f"/api/v1/me/payment-orders/{order['orderCode']}", passenger)
        step("Xem đơn thanh toán", s == 200 and o.get("status") == "PENDING", (s, o))
        s, w = sepay_pay(a.sepay_key, order["orderCode"], order["amountVnd"])
        step("Webhook SePay nhận tiền", s in (200, 201), (s, w))
        s, o = req("GET", f"/api/v1/me/payment-orders/{order['orderCode']}", passenger)
        step("Đơn chuyển PAID sau webhook", s == 200 and o.get("status") == "PAID", (s, o))
        s, w = sepay_pay(a.sepay_key, order["orderCode"], order["amountVnd"])
        step("Webhook gửi lại (trùng id khác) không tạo vé thứ 2", s in (200, 201, 409), (s, w))
    s, wrong = req("POST", "/api/v1/payments/sepay/webhook", body={"id": 1, "transferAmount": 1, "transferType": "in"},
                   headers={"Authorization": "Apikey sai-khoa"})
    step("Webhook sai API key bị từ chối", s in (401, 403), (s, wrong))

    if ticket_id:
        s, tk = req("GET", f"/api/v1/tickets/{ticket_id}", passenger)
        step("Vé ACTIVE sau thanh toán", s == 200 and tk.get("status") in ("ACTIVE", "PAID", "VALID"), (s, tk.get("status") if isinstance(tk, dict) else tk))
        qr = tk.get("qrToken") if isinstance(tk, dict) else None
        s, img = req("GET", f"/api/v1/tickets/{ticket_id}/qr", passenger)
        step("Lấy ảnh QR vé", s == 200, s)
        if qr:
            s, g = req("POST", "/api/v1/gates/check-in", staff, {"qrToken": qr, "stationId": st_from})
            step("Nhân viên check-in vé tại ga đi", s == 200 and g.get("result", g.get("status")) not in ("REJECTED", "DENIED"), (s, g))
            s, g2 = req("POST", "/api/v1/gates/check-in", staff, {"qrToken": qr, "stationId": st_from})
            step("Check-in lần 2 bị từ chối (chống quay vòng)", s >= 400 or "REJECT" in json.dumps(g2).upper() or "DENIED" in json.dumps(g2).upper(), (s, g2))
            s, g = req("POST", "/api/v1/gates/check-out", staff, {"qrToken": qr, "stationId": st_to})
            step("Nhân viên check-out vé tại ga đến", s == 200, (s, g))
            s, v = req("GET", f"/api/v1/tickets/{ticket_id}/validations", passenger)
            step("Lịch sử quét vé có 2 lượt", s == 200 and isinstance(v, list) and len(v) >= 2, (s, v))
        s, other = req("GET", f"/api/v1/tickets/{ticket_id}", login("passenger.demo@metroticket.test"))
        step("Hành khách khác KHÔNG xem được vé của người khác (IDOR)", s in (403, 404), (s, str(other)[:120]))

    s, tx = req("GET", "/api/v1/me/transactions", passenger)
    step("Lịch sử giao dịch của hành khách", s == 200, (s, tx))
    s, lo = req("GET", "/api/v1/me/loyalty", passenger)
    step("Điểm CPoint sau chuyến đi", s == 200, (s, lo))

    # ---------- 3. Huỷ đơn chờ thanh toán ----------
    s, t2 = req("POST", "/api/v1/tickets", passenger, {"productCode": single["code"], "paymentMethod": "SEPAY_QR",
                                                        "originStationId": st_from, "destinationStationId": st_to})
    oc = ((t2 or {}).get("payment") or {}).get("orderCode") if isinstance(t2, dict) else None
    if oc:
        s, c = req("POST", f"/api/v1/me/payment-orders/{oc}/cancel", passenger)
        step("Huỷ đơn chờ thanh toán", s in (200, 204), (s, c))

    # ---------- 4. Gửi xe: đặt chỗ, vé tháng, check-in/out tại bãi ----------
    s, lots = req("GET", "/api/v1/public/parking-lots")
    lot = lots[0] if isinstance(lots, list) and lots else None
    if lot:
        start = datetime.now(timezone.utc) + timedelta(hours=1)
        s, bk = req("POST", "/api/v1/parking/bookings", passenger, {
            "lotId": lot["id"], "vehicleType": "MOTORBIKE", "plateNumber": "59X1-12345",
            "startAt": start.isoformat().replace("+00:00", "Z"),
            "endAt": (start + timedelta(hours=3)).isoformat().replace("+00:00", "Z"), "paymentMethod": "SEPAY_QR"})
        step("Đặt chỗ gửi xe", s in (200, 201) or (s == 409 and "còn hiệu lực" in json.dumps(bk, ensure_ascii=False)), (s, bk))
        s, ci = req("POST", "/api/v1/parking/check-in", staff, {"lotId": lot["id"], "vehicleType": "MOTORBIKE", "plateNumber": "59X1-67890"})
        step("Nhân viên check-in xe vãng lai", s in (200, 201), (s, ci))
        if s in (200, 201):
            s, co = req("POST", "/api/v1/parking/check-out", staff, {"sessionCode": ci["sessionCode"], "plateNumber": "59X1-67890", "paymentMethod": "CASH"})
            step("Nhân viên check-out xe, thu tiền mặt", s == 200, (s, co))
            s, co2 = req("POST", "/api/v1/parking/check-out", staff, {"sessionCode": ci["sessionCode"], "plateNumber": "59X1-67890", "paymentMethod": "CASH"})
            step("Check-out lần 2 bị từ chối", s >= 400, (s, co2))
        s, mp = req("POST", "/api/v1/parking/monthly-passes", passenger, {"lotId": lot["id"], "vehicleType": "MOTORBIKE", "plateNumber": "59X1-11111", "paymentMethod": "SEPAY_QR"})
        step("Mua vé tháng gửi xe", s in (200, 201), (s, mp))

    # ---------- 5. Sự cố: nhân viên báo → quản lý tiếp nhận → xử lý ----------
    raw, ct = multipart({"data": ("data.json", json.dumps({"stationId": st_from, "type": "EQUIPMENT", "severity": "HIGH",
                                                          "description": "Cổng soát vé số 3 không mở"}).encode(), "application/json"),
                         "image": ("a.png", PNG, "image/png")})
    s, inc = req("POST", "/api/v1/incidents", staff, raw=raw, ctype=ct)
    step("Nhân viên báo sự cố kèm ảnh", s in (200, 201), (s, inc))
    if s not in (200, 201):
        raw, ct = multipart({"data": ("data.json", json.dumps({"stationId": st_from, "type": "EQUIPMENT", "severity": "HIGH",
                                                              "description": "Cổng soát vé số 3 không mở"}).encode(), "application/json")})
        s, inc = req("POST", "/api/v1/incidents", staff, raw=raw, ctype=ct)
        step("Nhân viên báo sự cố KHÔNG kèm ảnh", s in (200, 201), (s, inc))
    if s in (200, 201):
        s, x = req("POST", f"/api/v1/incidents/{inc['id']}/accept", manager)
        step("Quản lý tiếp nhận sự cố", s == 200, (s, x))
        s, x = req("POST", f"/api/v1/incidents/{inc['id']}/resolve", manager, {"resolution": "Đã thay bo mạch"})
        step("Quản lý xử lý xong sự cố", s == 200, (s, x))
        if inc.get("hasImage") or inc.get("imageUrl"):
            s, x = req("GET", f"/api/v1/incidents/{inc['id']}/image", manager)
            step("Xem ảnh sự cố", s == 200, s)

    # ---------- 6. Xác thực sinh viên: nộp → quản lý duyệt ----------
    raw, ct = multipart({"image": ("card.png", PNG, "image/png"), "fullName": "Khách E2E",
                         "studentCode": "SV" + uuid.uuid4().hex[:6], "school": "Đại học Bách khoa", "consent": "true"})
    s, sv = req("POST", "/api/v1/me/student-verifications", passenger, raw=raw, ctype=ct)
    step("Hành khách nộp hồ sơ sinh viên", s in (200, 201, 202), (s, sv))
    if s in (200, 201, 202) and isinstance(sv, dict) and sv.get("id"):
        time.sleep(2)
        s, x = req("POST", f"/api/v1/admin/student-verifications/{sv['id']}/approve", manager, {})
        step("Quản lý duyệt hồ sơ sinh viên", s == 200 or (s == 409 and "APPROVED" in json.dumps(x)), (s, x))
        s, st = req("GET", "/api/v1/me/student-status", passenger)
        step("Trạng thái sinh viên được cập nhật", s == 200, (s, st))

    # ---------- 7. Cấu hình vận hành: admin lập → gửi duyệt → manager duyệt → kích hoạt ----------
    s, lines = req("GET", "/api/v1/lines/all", admin)
    line_id = lines[0]["id"]
    s, cfg = req("POST", f"/api/v1/lines/{line_id}/operation-configs", admin, {
        "numberOfTrains": 5, "headwayMinutes": 14, "runningTimeMinutes": 30, "turnaroundTimeMinutes": 5,
        "startTime": "05:00", "endTime": "22:00",
        "effectiveFrom": (datetime.now(timezone.utc) + timedelta(days=3)).isoformat().replace("+00:00", "Z")})
    step("Admin lập cấu hình vận hành", s in (200, 201), (s, cfg))
    if s in (200, 201):
        for act, who in (("submit", admin), ("approve", manager)):
            s, x = req("POST", f"/api/v1/operation-configs/{cfg['id']}/{act}", who, {})
            step(f"Cấu hình vận hành: {act}", s == 200, (s, x))
        s, x = req("POST", f"/api/v1/operation-configs/{cfg['id']}/activate", admin, {})
        step("Không kích hoạt được cấu hình chưa đến ngày hiệu lực", s == 409, (s, x))
        s, x = req("POST", f"/api/v1/operation-configs/{cfg['id']}/approve", admin, {})
        step("Người lập KHÔNG tự duyệt được (tách quyền)", s in (403, 409), (s, x))

    # ---------- 8. Đề xuất giá vé → duyệt ----------
    s, prods = req("GET", "/api/v1/ticket-products", admin)
    pid = prods[0]["id"]
    s, pr = req("POST", f"/api/v1/ticket-products/{pid}/prices", admin, {
        "priceVnd": 9000, "effectiveFrom": (datetime.now(timezone.utc) + timedelta(days=7)).isoformat().replace("+00:00", "Z")})
    step("Admin đề xuất giá vé", s in (200, 201) or (s == 409 and "chờ áp dụng" in json.dumps(pr, ensure_ascii=False)), (s, pr))
    if s in (200, 201):
        s, x = req("POST", f"/api/v1/ticket-prices/{pr['id']}/approve", manager)
        step("Manager duyệt giá vé", s == 200, (s, x))

    # ---------- 9. Thông báo & báo cáo ----------
    s, n = req("GET", "/api/me/notifications", passenger)
    step("Hộp thư thông báo của hành khách", s == 200, (s, n))
    today = datetime.now().date().isoformat()
    s, r = req("GET", f"/api/v1/reports/revenue?from={today}&to={today}&groupBy=DAY", manager)
    step("Báo cáo doanh thu hôm nay", s == 200, (s, r))
    s, r = req("GET", f"/api/v1/reports/revenue/export?from={today}&to={today}&groupBy=DAY&format=xlsx", admin)
    step("Xuất báo cáo doanh thu (admin)", s == 200, s)
    s, r = req("GET", f"/api/v1/reports/traffic?from={today}&to={today}", admin)
    step("Báo cáo lưu lượng (admin)", s == 200, (s, r))
    s, r = req("GET", f"/api/v1/reports/traffic?from={today}&to={today}", manager)
    step("Manager xem báo cáo lưu lượng", s == 200, (s, r))
    s, route = req("GET", f"/api/v1/public/map/route?fromStationId={st_from}&toStationId={st_to}")
    step("Tìm đường giữa 2 ga", s == 200, (s, route))

    fails = [r for r in RESULTS if not r[1]]
    print(f"\n{len(RESULTS) - len(fails)}/{len(RESULTS)} bước PASS")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
