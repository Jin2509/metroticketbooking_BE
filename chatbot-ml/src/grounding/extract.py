"""Lấy dữ kiện có cấu trúc trong câu tiếng Việt: ga, tuyến, tiền, giờ, ngày, thời lượng, phần trăm, khoảng cách, số.

Dùng cho cả câu trả lời của bot lẫn các đoạn chữ trong kết quả hàm, để hai bên cùng một cách chuẩn hoá.
Giới hạn: không đọc số viết bằng chữ ("hai tuyến"); phần đó đo bằng bộ đánh giá có người đọc.
"""
import re
from dataclasses import dataclass

from ..normalize.diacritics import flatten
from ..normalize.time_parser import CLOCK, clocks


@dataclass(frozen=True)
class Value:
    kind: str           # money | time | date | duration | percent | distance | speed | code | number
    value: object
    start: int
    end: int
    tolerance: float = 0


NUMBER = r"\d+(?:[.,]\d+)*"
NOT_IN_NUMBER = r"(?<![\d.,])"
UNITS = [
    ("code", re.compile(r"\b(?:kb-[a-z0-9]+-\d+|faq-\d+)\b")),
    ("date", re.compile(r"\b(\d{4})-(\d{2})-(\d{2})(?!\d)")),
    ("date", re.compile(r"(?<![\d/])(\d{1,2})/(\d{1,2})(?:/(\d{4}))?(?![\d/])")),
    ("date", re.compile(r"\bngay (\d{1,2}) thang (\d{1,2})(?: nam (\d{4}))?\b")),
    ("money", re.compile(rf"{NOT_IN_NUMBER}({NUMBER})\s*(nghin|ngan|k|trieu)?\s*(dong|vnd|d)\b")),
    ("money", re.compile(rf"{NOT_IN_NUMBER}({NUMBER})\s*(nghin|ngan|k|trieu)\b()")),
    ("speed", re.compile(rf"{NOT_IN_NUMBER}({NUMBER})\s*km/h\b")),
    ("distance", re.compile(rf"{NOT_IN_NUMBER}({NUMBER})\s*(km|ki lo met|m|met)\b")),
    ("percent", re.compile(rf"{NOT_IN_NUMBER}({NUMBER})\s*(?:%|phan tram\b)")),
    ("time", CLOCK),
    ("duration", re.compile(rf"{NOT_IN_NUMBER}({NUMBER})\s*(phut|giay|tieng|ngay|thang|tuan)\b")),
    ("number", re.compile(rf"{NOT_IN_NUMBER}({NUMBER})(?![\d])")),
]
MINUTES = {"phut": 1, "giay": 1 / 60, "tieng": 60, "ngay": 1440, "tuan": 10080, "thang": 43200}
MULTIPLIER = {None: 1, "": 1, "nghin": 1000, "ngan": 1000, "k": 1000, "trieu": 1_000_000}
LIST_MARK = re.compile(r"(?m)^[ \t]*\d{1,2}[.)](?=\s)")


def number(text):
    """`15.000` và `15,000` là mười lăm nghìn; `1,2` và `1.2` là số thập phân."""
    if re.fullmatch(r"\d{1,3}(?:[.,]\d{3})+", text):
        return float(re.sub(r"[.,]", "", text))
    try:
        return float(text.replace(",", "."))
    except ValueError:                                  # ví dụ mã "1.2.3"
        return float(re.sub(r"[.,]", "", text))


def date_value(kind_index, match):
    if kind_index == 1:
        year, month, day = match.groups()
    else:
        day, month, year = match.groups()
    return (int(year) if year else None, int(month), int(day))


def values(text, blocked=()):
    """Mọi giá trị trong câu. `blocked`: các đoạn (đầu, cuối) là tên ga/tuyến, không được đọc thành số."""
    flat = list(flatten(text))
    for start, end in list(blocked) + [m.span() for m in LIST_MARK.finditer("".join(flat))]:
        flat[start:end] = "\x00" * (end - start)
    flat, found = "".join(flat), []
    for index, (kind, pattern) in enumerate(UNITS):
        if kind == "time":
            matches = [(value, start, end, 0) for value, start, end in clocks(flat)]
        else:
            matches = [(*read(index, kind, m), m) for m in pattern.finditer(flat)]
            matches = [(value, m.start(), m.end(), tolerance) for value, tolerance, m in matches]
        for value, start, end, tolerance in matches:
            found.append(Value(kind, value, start, end, tolerance))
            flat = flat[:start] + "\x00" * (end - start) + flat[end:]
    return sorted(found, key=lambda v: v.start)


def read(index, kind, match):
    """(giá trị chuẩn, sai số cho phép)."""
    if kind == "code":
        return match[0].upper(), 0
    if kind == "date":
        return date_value(index, match), 0
    amount = number(match[1])
    if kind == "money":
        return round(amount * MULTIPLIER[match[2]]), 0
    if kind == "distance":
        return (amount * 1000, 50) if match[2] in ("km", "ki lo met") else (amount, 0)
    if kind == "duration":
        return amount * MINUTES[match[2]], 0
    return amount, 0
