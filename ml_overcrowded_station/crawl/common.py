"""Phần dùng chung của các crawler: cấu hình, HTTP có thử lại, ghi file an toàn, khoảng cách."""
import csv
import hashlib
import json
import math
import os
import time
from datetime import datetime, timezone
from pathlib import Path

import requests
import yaml

ROOT = Path(__file__).resolve().parent.parent
RETRYABLE = {408, 429, 500, 502, 503, 504}


class CrawlError(Exception):
    """Lỗi đã biết, in ra cho người dùng mà không cần traceback."""


def load_yaml(name):
    return yaml.safe_load((ROOT / "configs" / name).read_text(encoding="utf-8"))


def path(relative):
    return ROOT / relative


def secret(name):
    """Đọc khóa từ biến môi trường, sau đó tới ml_overcrowded_station/.env."""
    if os.environ.get(name):
        return os.environ[name]
    env_file = ROOT / ".env"
    if env_file.exists():
        for line in env_file.read_text(encoding="utf-8").splitlines():
            key, _, value = line.partition("=")
            if key.strip() == name and value.strip():
                return value.strip().strip("'\"")
    raise CrawlError(f"Thiếu {name}: đặt trong ml_overcrowded_station/.env (mẫu: .env.example)")


def get(config, url, params=None, stream=False, max_attempts=None):
    """GET có thử lại. Thông báo lỗi không chứa tham số, vì khóa API có thể nằm trong đó."""
    http = config["http"]
    attempts = max_attempts or http["max_attempts"]
    for attempt in range(1, attempts + 1):
        try:
            response = requests.get(url, params=params, stream=stream, timeout=http["timeout_seconds"],
                                    headers={"User-Agent": http["user_agent"]})
            if response.ok:
                return response
            reason, retryable = f"HTTP {response.status_code}", response.status_code in RETRYABLE
            response.close()
        except requests.RequestException as error:
            reason, retryable = type(error).__name__, True
        if not retryable or attempt == attempts:
            raise CrawlError(f"{url}: {reason} sau {attempt} lần thử")
        time.sleep(http["backoff_seconds"] * 2 ** (attempt - 1))


def write_atomic(target, data):
    """Ghi qua file tạm rồi đổi tên, để không bao giờ để lại file dở dang."""
    target.parent.mkdir(parents=True, exist_ok=True)
    temporary = target.with_name(target.name + ".part")
    temporary.write_bytes(data if isinstance(data, bytes) else data.encode("utf-8"))
    temporary.replace(target)


def download(config, url, target):
    target.parent.mkdir(parents=True, exist_ok=True)
    temporary = target.with_name(target.name + ".part")
    try:
        with get(config, url, stream=True) as response, temporary.open("wb") as out:
            expected = response.headers.get("Content-Length")
            for chunk in response.iter_content(1 << 20):
                out.write(chunk)
    except requests.RequestException as error:
        temporary.unlink(missing_ok=True)
        raise CrawlError(f"{url}: đứt kết nối ({type(error).__name__})") from None
    if expected and temporary.stat().st_size != int(expected):
        temporary.unlink()
        raise CrawlError(f"{url}: tải thiếu dữ liệu")
    temporary.replace(target)


def record(folder, name, **info):
    """Ghi nguồn gốc của file vào manifest.json để truy vết dữ liệu đã dùng khi train."""
    manifest_path = folder / "manifest.json"
    manifest = json.loads(manifest_path.read_text(encoding="utf-8")) if manifest_path.exists() else {}
    digest = hashlib.sha256()
    with (folder / name).open("rb") as source:
        for chunk in iter(lambda: source.read(1 << 20), b""):
            digest.update(chunk)
    manifest[name] = {"sha256": digest.hexdigest(), "bytes": (folder / name).stat().st_size,
                      "fetched_at": datetime.now(timezone.utc).isoformat(timespec="seconds"), **info}
    write_atomic(manifest_path, json.dumps(manifest, ensure_ascii=False, indent=2))


def read_csv(file):
    with file.open(encoding="utf-8-sig", newline="") as source:
        yield from csv.DictReader(source)


def meters(lat1, lon1, lat2, lon2):
    p1, p2 = math.radians(lat1), math.radians(lat2)
    a = (math.sin((p2 - p1) / 2) ** 2
         + math.cos(p1) * math.cos(p2) * math.sin(math.radians(lon2 - lon1) / 2) ** 2)
    return 2 * 6371000 * math.asin(math.sqrt(a))
