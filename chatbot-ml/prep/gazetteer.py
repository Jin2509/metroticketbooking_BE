"""D3: tên gọi khác của ga và tuyến, sinh từ bản chụp sơ đồ tổng quát quy hoạch (stations.csv, lines.csv).

Mỗi mục ghi rõ ga/tuyến đã khai thác hay chưa (`operating`), để mô hình nhận ra cả tên ga/tuyến quy hoạch
và chatbot trả lời đúng "tuyến 3A chưa khai thác" thay vì không hiểu câu hỏi.
"""
import json
import re
import unicodedata

from .common import PrepError, load_lines, load_stations, path, write_atomic

# Cách viết tắt hay gặp trong câu hỏi của hành khách.
ABBREVIATIONS = [
    ("Bến xe ", "BX "),
    ("Đại học Quốc gia", "ĐHQG"),
    ("Khu Công nghệ cao", "Khu CNC"),
    ("Sân bay ", "SB "),
    ("Công viên ", "CV "),
    ("Ngã sáu ", "Ngã 6 "),
    ("Ngã tư ", "Ngã 4 "),
    ("Nhà hát Thành phố", "Nhà hát TP"),
    ("Khu đô thị ", "KĐT "),
]


def unaccent(text):
    """Bỏ dấu tiếng Việt, kể cả đ/Đ (NFD không tách được)."""
    text = text.replace("đ", "d").replace("Đ", "D")
    return "".join(c for c in unicodedata.normalize("NFD", text) if unicodedata.category(c) != "Mn")


def variants(*names):
    """Mỗi cách gọi kèm bản viết thường không dấu; giữ thứ tự, bỏ trùng (không phân biệt hoa thường)."""
    seen, result = set(), []
    for name in names:
        for item in (name, unaccent(name).lower()):
            item = re.sub(r"\s+", " ", item).strip()
            if item and item.lower() not in seen:
                seen.add(item.lower())
                result.append(item)
    return result


def station_aliases(name, code):
    short = name
    for long, abbreviation in ABBREVIATIONS:
        short = short.replace(long, abbreviation)
    names = [name, f"ga {name}", f"nhà ga {name}"]
    if short != name:
        names += [short, f"ga {short}"]
    return variants(*names, code)


def line_aliases(line):
    number = line["line_number"] or re.sub(r"^[A-Za-z]+-0*", "", line["code"])
    names = [f"Tuyến {number}", f"tuyến số {number}", f"tuyến metro {number}", f"metro số {number}",
             f"metro {number}", f"line {number}", f"tuyến {line['name']}", line["name"]]
    # "Bến Thành - Tân Kiên" còn được gọi theo thứ tự ngược lại.
    ends = [part.strip() for part in line["name"].split(" - ")]
    if len(ends) == 2:
        names.append(f"{ends[1]} - {ends[0]}")
    return variants(*names, line["code"])


def build(config):
    station_rows = load_stations(config)
    line_rows = load_lines(config)
    if not line_rows:
        raise PrepError("Chưa có lines.csv: chạy `python -m crawl stations` trong ml_overcrowded_station")
    by_code = {line["code"]: line for line in line_rows}
    station_items = []
    for s in station_rows:
        codes = [c for c in s["lines"].split(";") if c]
        missing = [c for c in codes if c not in by_code]
        if missing:
            raise PrepError(f"Ga {s['code']} thuộc tuyến chưa có trong lines.csv: {', '.join(missing)}")
        station_items.append({
            "code": s["code"], "canonical": s["name"], "aliases": station_aliases(s["name"], s["code"]),
            "lat": s["lat"], "lon": s["lon"], "lines": codes,
            "lines_operating": [c for c in s["lines_operating"].split(";") if c],
            "operating": s["operating"], "is_interchange": s["is_interchange"] == "1",
        })
    line_items = []
    for line in line_rows:
        number = line["line_number"] or line["code"]
        line_items.append({
            "code": line["code"], "canonical": f"Tuyến {number}", "name": line["name"],
            "aliases": line_aliases(line), "status": line["status"], "operating": line["operating"],
            "expected_open_year": int(line["expected_open_year"]) if line["expected_open_year"] else None,
            "opened_at": line["opened_at"] or None,
            "stations": [s["code"] for s in station_items if line["code"] in s["lines"]],
        })
    folder = path(config["gazetteer"]["output"])
    write_atomic(folder / "stations.jsonl", to_jsonl(station_items))
    write_atomic(folder / "lines.jsonl", to_jsonl(line_items))
    aliases = sum(len(item["aliases"]) for item in station_items + line_items)
    print(f"D3: {len(station_items)} ga, {len(line_items)} tuyến, {aliases} cách gọi → {folder}")


def to_jsonl(items):
    return "".join(json.dumps(item, ensure_ascii=False) + "\n" for item in items)
