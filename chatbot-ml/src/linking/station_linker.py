"""Tra ga, tuyến từ chữ khách gõ. `find_stations`, `line_matches` là bản Python của cách tra thử nghiệm trong
`ChatbotTools.java` (cờ accuracy bật); `mentions` tìm mọi ga/tuyến được nhắc trong một câu."""
import json
import re
from dataclasses import dataclass
from pathlib import Path

from ..normalize.diacritics import flatten, fold
from ..normalize.teencode import place_key

ROOT = Path(__file__).resolve().parents[2]
MAX_MATCHES = 3
STATION_PREFIX = re.compile(r"^(?:nha ga|ga metro|ga|tram|station|metro) (?=.)")
PREFIX_ONLY = {"ga", "tram", "nha ga", "station", "metro", "ga metro"}
LINE_PREFIX = re.compile(r"^(tuyen metro so|tuyen metro|tuyen so|metro so|tuyen|metro|line)\s+")
LINE_NUMBER = re.compile(r"(?:^|\b(?:tuyen|metro|line|so)\s*)(\d{1,2}[a-z]?)\b")
# Đuôi tên ga mà khách hay gọi tắt ("suối tiên", "miền tây"), trừ các cụm quá chung. "tu ga" là đuôi của "Ngã tư Ga"
# nhưng bỏ dấu thì trùng với "từ ga ...".
GENERIC_TAILS = {"thanh pho", "quoc gia", "sai gon", "nghe cao", "giuoc moi", "tu ga"}


@dataclass(frozen=True)
class Mention:
    kind: str           # station | line
    codes: tuple        # nhiều mã khi chưa rõ ("tuyến 3" → 3A, 3B)
    start: int
    end: int


def distance(a, b, limit):
    previous = list(range(len(b) + 1))
    for i, x in enumerate(a, 1):
        current = [i]
        for j, y in enumerate(b, 1):
            current.append(min(current[-1] + 1, previous[j] + 1, previous[j - 1] + (x != y)))
        if min(current) > limit:
            return limit + 1
        previous = current
    return previous[-1]


def similar(a, b):
    """Từ 4–6 ký tự lệch tối đa 1, từ 7 ký tự lệch tối đa 2; từ ngắn phải khớp đúng để "ga" không thành "ba"."""
    if a == b:
        return True
    shorter = min(len(a), len(b))
    if shorter < 4 or abs(len(a) - len(b)) > 2:
        return False
    allowed = 2 if shorter >= 7 else 1
    return distance(a, b, allowed) <= allowed


def covers(words, query):
    remaining = list(words)
    for q in query:
        index = next((i for i, w in enumerate(remaining) if similar(w, q)), None)
        if index is None:
            return False
        remaining.pop(index)
    return True


def strip_station(key):
    return "" if key in PREFIX_ONLY else STATION_PREFIX.sub("", key, count=1)


class Gazetteer:
    """D3: ga và tuyến theo quy hoạch, đọc từ `data/processed/d3_gazetteer`."""

    def __init__(self, stations, lines):
        self.stations = {s["code"]: s for s in stations}
        self.lines = {line["code"]: line for line in lines}
        self.keys = {code: strip_station(place_key(s["canonical"])).split() for code, s in self.stations.items()}
        self.numbers = {code: fold(line["canonical"]).removeprefix("tuyen ") for code, line in self.lines.items()}
        self.aliases = self._aliases()
        words = sorted(self.aliases, key=len, reverse=True)
        self.pattern = re.compile(r"(?<![a-z0-9])(?:" + "|".join(r"[^a-z0-9]+".join(map(re.escape, w.split())) for w in words)
                                  + r")(?![a-z0-9])")

    @classmethod
    def load(cls, folder=ROOT / "data/processed/d3_gazetteer"):
        read = lambda name: [json.loads(line) for line in (folder / name).read_text(encoding="utf-8").splitlines() if line]
        return cls(read("stations.jsonl"), read("lines.jsonl"))

    def _aliases(self):
        result, tails = {}, {}
        for code, s in self.stations.items():
            for alias in s["aliases"]:
                result.setdefault(fold(alias), ("station", (code,)))
            words = self.keys[code]
            for start in range(1, len(words) - 1):
                tails.setdefault(" ".join(words[start:]), set()).add(code)
        for tail, codes in tails.items():
            if len(codes) == 1 and tail not in GENERIC_TAILS:
                result.setdefault(tail, ("station", tuple(codes)))
        for code, line in self.lines.items():
            for alias in line["aliases"]:
                result[fold(alias)] = ("line", (code,))
        # "tuyến 3" khi chỉ có 3A và 3B: giữ cả hai để hỏi lại.
        groups = {}
        for code, number in self.numbers.items():
            if not number.isdigit():
                groups.setdefault(re.sub(r"\D", "", number), []).append(code)
        for number, codes in groups.items():
            for prefix in ("tuyen", "tuyen so", "tuyen metro", "metro so", "metro", "line"):
                result.setdefault(f"{prefix} {number}", ("line", tuple(sorted(codes))))
        return result

    def mentions(self, text, strict=False):
        """Ga/tuyến được nhắc trong câu, khớp dài nhất trước. `strict` (câu trả lời của bot): tên phải viết hoa,
        để "dân chủ" hay "hòa bình" trong câu thường không bị coi là tên ga."""
        flat, found = flatten(text), []
        for match in self.pattern.finditer(flat):
            kind, codes = self.aliases[re.sub(r"[^a-z0-9]+", " ", match[0])]
            if strict and kind == "station" and not any(c.isupper() for c in text[match.start():match.end()]):
                continue
            found.append(Mention(kind, codes, match.start(), match.end()))
        return found

    def find_stations(self, name):
        """Mã ga khớp: đúng mã → đúng tên → tên chứa đủ từ → gần đúng. Nhiều ga cùng khớp thì trả hết để hỏi lại."""
        by_code, query = strip_station(fold(name)), strip_station(place_key(name))
        if not query or not by_code:
            return []
        for code in self.stations:
            if fold(code) == by_code:
                return [code]
        words = query.split()
        for code, key in self.keys.items():
            if key == words:
                return [code]
        length = lambda code: len(fold(self.stations[code]["canonical"]))
        found = [c for c, key in self.keys.items() if set(words) <= set(key)]
        found = found or [c for c, key in self.keys.items() if covers(key, words)]
        return sorted(found, key=length)[:MAX_MATCHES]

    def line_matches(self, name):
        if not (name or "").strip():
            return []
        folded = fold(name)
        for code in self.lines:
            if fold(code) == folded:
                return [code]
        number = LINE_NUMBER.search(folded)
        if number:
            exact = [c for c, n in self.numbers.items() if n == number[1]]
            similar_numbers = sorted((c for c, n in self.numbers.items() if re.fullmatch(re.escape(number[1]) + "[a-z]", n)),
                                     key=self.numbers.get)
            if exact or similar_numbers:
                return exact[:1] or similar_numbers[:MAX_MATCHES]
        words = LINE_PREFIX.sub("", place_key(name)).split()
        if not words:
            return []
        names = {code: place_key(line["name"]).split() for code, line in self.lines.items()}
        found = [c for c, key in names.items() if set(words) <= set(key)] or [c for c, key in names.items() if covers(key, words)]
        return found[:MAX_MATCHES]

    def name(self, code):
        item = self.stations.get(code) or self.lines.get(code)
        return item["canonical"] if item else code
