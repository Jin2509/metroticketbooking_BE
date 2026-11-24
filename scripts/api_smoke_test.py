#!/usr/bin/env python3
"""Smoke test BE đang chạy: gọi mọi endpoint GET với từng vai trò demo, báo lỗi 5xx / 404 / sai quyền.

Cần BE đang chạy và đã nạp seed/metro-demo-seed.sql (tài khoản *.demo@metroticket.test).
Chạy:  python3 scripts/api_smoke_test.py --base http://localhost:8081 [--out smoke.json]
Exit 1 nếu có endpoint trả 5xx.
"""
from __future__ import annotations

import argparse
import json
import re
import sys
import urllib.error
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
from api_contract_check import be_endpoints  # noqa: E402

PASSWORD = "Doi-Mat-Khau-Nay@123"
ROLES = {
    "ADMIN": "admin.demo@metroticket.test",
    "MANAGER": "manager.demo@metroticket.test",
    "STAFF": "staff.demo@metroticket.test",
    "PASSENGER": "passenger.demo@metroticket.test",
}
# Endpoint stream/nhị phân: chỉ kiểm mã trạng thái, không đọc hết body
STREAM = ("/notifications/stream",)


def call(base: str, method: str, path: str, token: str | None = None, body: object | None = None, timeout=15):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(base + path, data=data, method=method)
    if data:
        req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", f"Bearer {token}")
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            raw = b"" if any(s in path for s in STREAM) else r.read()
            return r.status, raw
    except urllib.error.HTTPError as e:
        return e.code, e.read()
    except Exception as e:  # timeout, connection reset
        return 0, str(e).encode()


def jget(base, path, token):
    s, raw = call(base, "GET", path, token)
    try:
        return json.loads(raw) if s == 200 else None
    except ValueError:
        return None


def first(data, *keys):
    """Lấy id đầu tiên từ list hoặc Page{content}."""
    if isinstance(data, dict):
        data = data.get("content") or data.get("items") or data.get("data") or data.get("lines") or data.get("stations")
    if isinstance(data, list) and data:
        for k in keys:
            if isinstance(data[0], dict) and data[0].get(k) is not None:
                return data[0][k]
    return None


def discover_ids(base: str, tok: dict[str, str]) -> dict[str, object]:
    a, p = tok["ADMIN"], tok["PASSENGER"]
    ids: dict[str, object] = {}
    lines = jget(base, "/api/v1/lines/all", a)
    ids["lineId"] = first(lines, "id")
    ids["lineCode"] = first(lines, "code")
    stations = jget(base, "/api/v1/stations/all", a)
    ids["stationId"] = first(stations, "id")
    ids["stationCode"] = first(stations, "code")
    ids["trainId"] = first(jget(base, "/api/v1/trains/all", a), "id")
    ids["productCode"] = first(jget(base, "/api/v1/public/ticket-products", None), "code")
    ids["productId"] = first(jget(base, "/api/v1/ticket-products", a), "id")
    ids["ticketId"] = first(jget(base, "/api/v1/me/tickets", p), "id")
    ids["lotId"] = first(jget(base, "/api/v1/public/parking-lots", None), "id")
    ids["userId"] = first(jget(base, "/api/admin/users", a), "id")
    ids["code"] = "ADMIN"
    ids["key"] = first(jget(base, "/api/v1/admin/system-params", a), "key")
    ids["svId"] = first(jget(base, "/api/v1/admin/student-verifications", a), "id")
    ids["campaignId"] = first(jget(base, "/api/v1/admin/notification-campaigns", a), "id")
    ids["announcementId"] = first(jget(base, "/api/v1/announcements", a), "id")
    ids["configId"] = first(jget(base, "/api/v1/operation-configs", a), "id")
    ids["transferId"] = first(jget(base, "/api/v1/line-transfers", a), "id")
    ids["bannerId"] = first(jget(base, "/api/content/banners", a), "id")
    ids["incidentId"] = first(jget(base, "/api/v1/incidents", a), "id")
    ids["orderCode"] = "MTQNOTEXIST"
    ids["sessionCode"] = "NOTEXIST"
    ids["sessionId"] = "00000000-0000-0000-0000-000000000000"
    return ids


PARAM_MAP = {
    "lineId": "lineId", "lineCode": "lineCode", "stationId": "stationId", "stationCode": "stationCode",
    "trainId": "trainId", "productCode": "productCode", "ticketId": "ticketId", "lotId": "lotId",
    "code": "code", "key": "key", "orderCode": "orderCode", "sessionCode": "sessionCode",
    "sessionId": "sessionId", "userId": "userId",
}
# {id} mơ hồ: đoán theo tiền tố đường dẫn
ID_BY_PREFIX = [
    ("/api/admin/users/", "userId"), ("/student-verifications/", "svId"),
    ("/notification-campaigns/", "campaignId"), ("/announcements/", "announcementId"),
    ("/operation-configs/", "configId"), ("/line-transfers/", "transferId"),
    ("/banners/", "bannerId"), ("/incidents/", "incidentId"), ("/ticket-products/", "productId"),
]

DEFAULT_QUERY = {
    "/api/v1/public/map/route": "from={stationCode}&to={stationCode2}",
    "/api/v1/public/fares/quote": "productCode={productCode}&fromStationId={stationId}&toStationId={stationId2}",
    "/api/v1/stations/nearest": "lat=10.7769&lng=106.7009",
    "/api/v1/bus/stops/nearby": "lat=10.7769&lng=106.7009",
}


def fill(path_tpl: str, raw_tpl: str, ids: dict[str, object]) -> str | None:
    names = re.findall(r"\{([^}]*)\}", raw_tpl)
    out = raw_tpl
    for n in names:
        key = PARAM_MAP.get(n)
        if n == "id" or key is None:
            key = next((k for pre, k in ID_BY_PREFIX if pre in raw_tpl), None)
        val = ids.get(key) if key else None
        if val is None:
            return None
        out = out.replace("{" + n + "}", str(val), 1)
    return out


def raw_templates() -> list[tuple[str, str]]:
    """(verb, path với tên biến) — cần tên biến để điền id đúng."""
    from api_contract_check import MAPPING, mapping_paths  # noqa
    root = Path(__file__).resolve().parent.parent / "src/main/java"
    out = []
    for f in root.rglob("*.java"):
        t = f.read_text(encoding="utf-8")
        if "@RestController" not in t:
            continue
        cls = t.find("class ")
        bases = [""]
        for m in MAPPING.finditer(t[:cls]):
            if m.group(1) == "Request":
                bases = mapping_paths(m.group(2))
        for m in MAPPING.finditer(t[cls:]):
            if m.group(1) == "Get":
                for b in bases:
                    for p in mapping_paths(m.group(2)):
                        out.append(("GET", re.sub(r"/+", "/", (b + "/" + p) if p else b).rstrip("/")))
    return sorted(set(out))


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://localhost:8081")
    ap.add_argument("--out", default=None)
    a = ap.parse_args()

    tok: dict[str, str] = {}
    for role, email in ROLES.items():
        s, raw = call(a.base, "POST", "/api/auth/login", body={"email": email, "password": PASSWORD})
        if s != 200:
            print(f"Không đăng nhập được {role}: {s} {raw[:200]!r}")
            return 2
        tok[role] = json.loads(raw)["accessToken"]

    ids = discover_ids(a.base, tok)
    stations = jget(a.base, "/api/v1/stations/all", tok["ADMIN"]) or []
    if isinstance(stations, list) and len(stations) > 1:
        ids["stationId2"], ids["stationCode2"] = stations[-1].get("id"), stations[-1].get("code")
    print("ID dùng để điền:", {k: v for k, v in ids.items() if v is not None})

    results = []
    for _, tpl in raw_templates():
        path = fill(tpl, tpl, ids)
        if path is None:
            results.append({"path": tpl, "role": "-", "status": "SKIP", "note": "không có id mẫu"})
            continue
        q = DEFAULT_QUERY.get(tpl)
        if q:
            try:
                path += "?" + q.format(**{k: v for k, v in ids.items() if v is not None})
            except KeyError:
                pass
        for role in [None, *ROLES]:
            s, raw = call(a.base, "GET", path, tok.get(role) if role else None)
            body = raw[:300].decode("utf-8", "ignore")
            results.append({"path": path, "tpl": tpl, "role": role or "ANON", "status": s, "body": body})

    bad5 = [r for r in results if isinstance(r["status"], int) and (r["status"] >= 500 or r["status"] == 0)]
    by_tpl: dict[str, dict[str, object]] = {}
    for r in results:
        by_tpl.setdefault(r.get("tpl", r["path"]), {})[r["role"]] = r["status"]
    print(f"\n{'ENDPOINT':70} ANON ADMIN MANAGER STAFF PASSENGER")
    for tpl, roles in by_tpl.items():
        row = " ".join(f"{str(roles.get(k, '')):>5}" for k in ("ANON", "ADMIN", "MANAGER", "STAFF", "PASSENGER"))
        flag = "  <== 5xx" if any(isinstance(v, int) and (v >= 500 or v == 0) for v in roles.values()) else ""
        if "-" in roles:
            row, flag = "SKIP (không có id mẫu)", ""
        print(f"{tpl:70} {row}{flag}")
    print(f"\nTổng: {len(by_tpl)} endpoint GET, {len(bad5)} lượt gọi lỗi 5xx/timeout")
    for r in bad5:
        print(f"  [{r['role']}] {r['path']} -> {r['status']} {r['body'][:200]}")
    if a.out:
        Path(a.out).write_text(json.dumps(results, ensure_ascii=False, indent=1), encoding="utf-8")
    return 1 if bad5 else 0


if __name__ == "__main__":
    sys.exit(main())
