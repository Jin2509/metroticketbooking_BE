#!/usr/bin/env python3
"""Đối chiếu endpoint giữa BE (Spring) với web (TS) và mobile (Flutter).

Chạy:  python3 scripts/api_contract_check.py [--web ../metrovn_fe] [--mobile ../metrobookingticket_mobile/metro_mobile]
In ra: endpoint FE/mobile gọi nhưng BE không có, và endpoint BE chưa client nào dùng.
Exit 1 nếu có endpoint client gọi mà BE không có.
"""
from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

MAPPING = re.compile(r'@(Get|Post|Put|Patch|Delete|Request)Mapping(?:\((.*?)\))?\s*\n', re.S)
STR = re.compile(r'"([^"]*)"')


def norm(path: str) -> str:
    """Thay mọi biến đường dẫn bằng {}, bỏ / cuối, bỏ query."""
    path = path.split("?")[0]
    path = re.sub(r"\{[^}]*\}", "{}", path)  # Spring {id}
    path = re.sub(r"\$\{[^}]*\}", "{}", path)  # TS/Dart ${x}
    path = re.sub(r"\$[A-Za-z_][A-Za-z0-9_]*", "{}", path)  # Dart $x
    path = re.sub(r"/+", "/", path).rstrip("/")
    return path or "/"


def mapping_paths(args: str | None) -> list[str]:
    if not args:
        return [""]
    m = re.search(r'(?:value|path)\s*=\s*\{?([^}]*?)\}?\s*(?:,|$)', args)
    src = m.group(1) if m else args.split("produces")[0].split("consumes")[0]
    paths = STR.findall(src)
    return paths or [""]


def be_endpoints() -> set[tuple[str, str]]:
    out: set[tuple[str, str]] = set()
    for f in (ROOT / "src/main/java").rglob("*.java"):
        text = f.read_text(encoding="utf-8")
        if "@RestController" not in text:
            continue
        cls = text.find("class ")
        bases = [""]
        for m in MAPPING.finditer(text[:cls]):
            if m.group(1) == "Request":
                bases = mapping_paths(m.group(2))
        for m in MAPPING.finditer(text[cls:]):
            verb = m.group(1).upper()
            if verb == "REQUEST":
                continue
            for b in bases:
                for p in mapping_paths(m.group(2)):
                    out.add((verb, norm(b + "/" + p if p else b)))
    for f in (ROOT / "src/main/java").rglob("*.java"):
        for m in re.finditer(r'addHandler\([^,]+,\s*"([^"]+)"', f.read_text(encoding="utf-8")):
            out.add(("WS", norm(m.group(1).replace("*", "{}"))))
    return out


def resolve_consts(text: str, consts: dict[str, str]) -> str:
    for name, val in consts.items():
        text = text.replace("${" + name + "}", val).replace("$" + name, val)
    return text


def client_paths(root: Path, exts: tuple[str, ...], consts: dict[str, str]) -> dict[str, set[str]]:
    """Trả về {path chuẩn hoá: {file:line}} của mọi chuỗi trông như endpoint."""
    found: dict[str, set[str]] = {}
    lit = re.compile(
        r"`([^`]*)`|"
        r"'((?:\\.|[^'\\]|\$\{[^}]*\})*)'|"
        r'"((?:\\.|[^"\\]|\$\{[^}]*\})*)"'
    )
    for f in root.rglob("*"):
        if f.suffix not in exts or any(p in f.parts for p in ("node_modules", "gen", "test", ".dart_tool", "build")):
            continue
        if ".test." in f.name or f.name.endswith("_test.dart"):
            continue
        text = f.read_text(encoding="utf-8", errors="ignore")
        local = dict(consts)
        for m in re.finditer(r"""(?:const|static const|final)\s+(_?[A-Za-z][A-Za-z0-9]*)\s*=\s*[`'"]((?:\$\{V1\})?/?[^`'"]*)[`'"]""", text):
            if m.group(2).startswith(("/api", "${V1}")):
                local[m.group(1)] = resolve_consts(m.group(2), local)
        # Helper dựng path động: const product = (id, action?) => `${V1}/ticket-products/${seg(id)}${action ? ...`
        for m in re.finditer(r"const (\w+) = \([^)]*action[^)]*\) =>\s*`([^`]*?)\$\{action", text):
            name, base = m.group(1), norm(resolve_consts(m.group(2), local))
            for i, line in enumerate(text.splitlines(), 1):
                for c in re.finditer(rf"\b{name}\(([^,()]*(?:\([^)]*\))?[^,()]*)(?:,\s*[\"']([\w/-]+)[\"'])?\)", line):
                    p = base + ("/" + c.group(2) if c.group(2) else "")
                    found.setdefault(norm(p), set()).add(f"{f.relative_to(root)}:{i}")
        for i, line in enumerate(text.splitlines(), 1):
            if line.lstrip().startswith(("//", "*", "/*")):
                continue
            scan_line = re.sub(
                r'''\$\{[A-Za-z_]\w*\[\s*(['"])[^'"]+\1\s*\]\}''',
                "{}",
                line,
            )
            for m in lit.finditer(scan_line):
                raw = next(group for group in m.groups() if group is not None)
                if "${l[" in raw or raw in ("/ws/?$", "/$"):
                    continue  # path ghép từ biến map hoặc regex, kiểm tay
                if "${action" in raw or raw.rstrip("/").endswith("${path}"):
                    continue  # đã xử lý ở helper phía trên
                raw = resolve_consts(raw, local)
                if re.fullmatch(r"/api/v1(?:\$\w+)+", raw):
                    continue  # không thể suy ra endpoint nếu còn biến ghép động
                if not (raw.startswith("/api") or "/ws/" in raw):
                    # Đường dẫn tương đối nối sau _base, ví dụ '/me/tickets'
                    base = local.get("_base") if f.suffix == ".dart" else None
                    if base and raw.startswith("/") and not raw.startswith(("/api", "/ws")) and re.match(r"/[a-z]", raw):
                        raw = base + raw
                    else:
                        continue
                if "/ws/" in raw:
                    raw = raw[raw.index("/ws/"):]
                found.setdefault(norm(raw), set()).add(f"{f.relative_to(root)}:{i}")
    return found


def matches(path: str, be_paths: set[str]) -> bool:
    return path in be_paths


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--web", default=str(ROOT.parent / "metrovn_fe"))
    ap.add_argument("--mobile", default=str(ROOT.parent / "metrobookingticket_mobile/metro_mobile"))
    a = ap.parse_args()

    be = be_endpoints()
    be_paths = {p for _, p in be}
    print(f"BE: {len(be)} endpoint (gồm WebSocket)\n")

    clients = {
        "web": client_paths(Path(a.web) / "src", (".ts", ".tsx"), {"V1": "/api/v1"}),
        "mobile": client_paths(Path(a.mobile) / "lib", (".dart",), {}),
    }
    missing = 0
    used: set[str] = set()
    for name, paths in clients.items():
        print(f"== {name}: {len(paths)} path")
        for p in sorted(paths):
            if p in ("/api/v1", "/api/auth", "/api/v1/{}", "/api/auth/{}", "/api/v1/admin", "/api/v1/reports", "/api/v1/me"):
                continue  # hằng tiền tố, không phải endpoint
            if matches(p, be_paths):
                used.add(p)
                continue
            missing += 1
            print(f"  [THIẾU Ở BE] {p}   <- {', '.join(sorted(paths[p])[:3])}")
        print()

    print("== Endpoint BE chưa client nào gọi (có thể là API cho cổng soát vé, webhook, hoặc còn thiếu UI):")
    for verb, p in sorted(be, key=lambda x: x[1]):
        if p not in used:
            print(f"  {verb:6} {p}")
    return 1 if missing else 0


if __name__ == "__main__":
    sys.exit(main())
