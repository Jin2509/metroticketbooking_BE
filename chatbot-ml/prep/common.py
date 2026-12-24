"""Phần dùng chung: cấu hình, bản chụp sơ đồ quy hoạch, ghi file an toàn."""
import csv
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parent.parent


class PrepError(Exception):
    """Lỗi đã biết, in ra cho người dùng mà không cần traceback."""


def load_yaml(name):
    return yaml.safe_load((ROOT / "configs" / name).read_text(encoding="utf-8"))


def path(relative):
    """Đường dẫn tính từ thư mục chatbot-ml; đường dẫn tuyệt đối giữ nguyên."""
    return ROOT / relative


def write_atomic(target, data):
    target.parent.mkdir(parents=True, exist_ok=True)
    temporary = target.with_name(target.name + ".part")
    temporary.write_text(data, encoding="utf-8")
    temporary.replace(target)


def read_csv(file):
    with file.open(encoding="utf-8-sig", newline="") as source:
        yield from csv.DictReader(source)


def load_stations(config):
    """Ga theo sơ đồ quy hoạch. Bản chụp do ml_overcrowded_station (`python -m crawl stations`) cập nhật từ backend."""
    file = path(config["master_plan"]["stations"])
    if not file.exists():
        raise PrepError(f"Chưa có {file}: chạy `python -m crawl stations` trong ml_overcrowded_station")
    return [{**row, "lat": float(row["lat"]), "lon": float(row["lon"]), "operating": row["operating"] == "1"}
            for row in read_csv(file)]


def load_lines(config):
    file = path(config["master_plan"]["lines"])
    if not file.exists():
        return []
    return [{**row, "operating": row["operating"] == "1"} for row in read_csv(file)]
