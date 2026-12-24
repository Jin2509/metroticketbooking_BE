"""Kiểm tra chéo các file cấu hình của mô hình dự báo, không gọi mạng."""

from . import stations
from .common import CrawlError, load_yaml, path, read_csv

def run(config):
    problems = []
    codes = set()
    for s in stations.load(config):
        if s["code"] in codes:
            problems.append(f"stations.csv: trùng mã {s['code']}")
        codes.add(s["code"])
        if not (8 <= s["lat"] <= 24 and 102 <= s["lon"] <= 110):
            problems.append(f"stations.csv: {s['code']} có tọa độ ngoài Việt Nam")

    lines = {line["code"]: line for line in stations.load_lines(config)}
    if lines:
        for s in stations.load(config):
            on = [c for c in s["lines"].split(";") if c]
            served = [c for c in s["lines_operating"].split(";") if c]
            for code in sorted(set(on) - set(lines)):
                problems.append(f"stations.csv: {s['code']} thuộc tuyến {code} chưa có trong lines.csv")
            if any(code in lines and not lines[code]["operating"] for code in served) or not set(served) <= set(on):
                problems.append(f"stations.csv: {s['code']} có lines_operating lệch với lines.csv")
            if s["operating"] != bool(served):
                problems.append(f"stations.csv: {s['code']} có operating lệch với lines_operating")

    problems += check_coords(config, codes)

    train = load_yaml("train.yaml")
    used = {name for group in train["m1_traffic"]["features"].values() for name in group}
    for name in sorted(used & set(train["forbidden_features"])):
        problems.append(f"train.yaml: m1_traffic dùng đặc trưng bị cấm '{name}'")
    if not 0 < train["m2_area"]["share_medium"] < train["m2_area"]["share_high"] < 1:
        problems.append("train.yaml: ngưỡng M2 phải tăng dần và nằm trong (0, 1)")
    levels = set(train["levels"]["order"])
    if set(train["levels"]["from_los"].values()) != levels or set(train["levels"]["from_speed_kmh"]) != levels:
        problems.append("train.yaml: bảng quy đổi mức kẹt không khớp levels.order")

    load_yaml("serve.yaml")

    if problems:
        raise CrawlError("Cấu hình có lỗi:\n  - " + "\n  - ".join(problems))
    operating = sum(1 for line in lines.values() if line["operating"])
    print(f"Cấu hình hợp lệ: {len(codes)} ga, {len(lines)} tuyến quy hoạch ({operating} đang khai thác)")


def check_coords(config, codes):
    """Tọa độ đối chiếu (lệnh `coords`) và tọa độ duyệt tay phải nằm trong TP.HCM và trỏ tới ga có thật."""
    settings, problems = config["coords"], []
    box = settings["bbox"]

    def inside(lat, lon):
        return box["south"] <= lat <= box["north"] and box["west"] <= lon <= box["east"]

    manual = path(settings["manual"])
    if manual.exists():
        from .coords import MANUAL_FIELDS
        with manual.open(encoding="utf-8") as file:
            header = file.readline().strip().split(",")
        if header != MANUAL_FIELDS:
            problems.append(f"{settings['manual']}: cột phải là {','.join(MANUAL_FIELDS)}")
        else:
            for row in read_csv(manual):
                if row["code"] not in codes:
                    problems.append(f"{settings['manual']}: mã ga {row['code']} không có trong stations.csv")
                elif not inside(float(row["lat"]), float(row["lon"])):
                    problems.append(f"{settings['manual']}: {row['code']} nằm ngoài TP.HCM")
                elif not row["source_url"] or not row["checked_by"]:
                    problems.append(f"{settings['manual']}: {row['code']} thiếu nguồn hoặc người kiểm tra")
    resolved = path(settings["output"])
    if resolved.exists():
        for row in read_csv(resolved):
            if row["code"] not in codes:
                problems.append(f"{settings['output']}: ga {row['code']} không còn trong stations.csv, chạy lại `coords`")
            elif not inside(float(row["lat"]), float(row["lon"])):
                problems.append(f"{settings['output']}: {row['code']} nằm ngoài TP.HCM")
    return problems
