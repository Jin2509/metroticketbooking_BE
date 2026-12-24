"""Tập dữ kiện của một lượt: gom từ kết quả hàm và mục tri thức. Câu hỏi của khách, tham số mô hình truyền vào hàm
và lịch sử hội thoại KHÔNG phải bằng chứng."""
import re
from dataclasses import dataclass, field
from datetime import datetime

from .extract import values

# Trường chép lại từ câu hỏi hoặc chỉ để vẽ bản đồ, không được tính là dữ kiện.
IGNORED = {"query", "argument", "latitude", "longitude", "lat", "lon", "lng", "id", "mapItems", "colorHex", "generatedAt"}
# Tham số của công thức tính giá, không phải giá phải trả: để lọt thì "giá vé 7.000đ" (giá sàn) sẽ được coi là đúng.
IGNORED |= {"farePerKmVnd", "roundingVnd", "minFareVnd"}
ENTITY_KEYS = ("station", "stationName", "line", "lineCode", "lineName", "code", "name", "fromStation", "toStation", "from", "to")


@dataclass(frozen=True)
class Fact:
    kind: str
    value: object
    entities: frozenset         # mã ga/tuyến mà giá trị thuộc về; rỗng là "chung"


@dataclass
class TurnEvidence:
    gazetteer: object
    facts: list = field(default_factory=list)
    entities: set = field(default_factory=set)
    usable: bool = False        # có ít nhất một kết quả hàm dùng được
    forecast: bool = False

    def add(self, result):
        """Gộp kết quả một hàm. Kết quả lỗi không phải bằng chứng cho bất cứ điều gì."""
        if isinstance(result, dict) and "error" in result:
            return self
        self.usable = True
        self._walk(result, frozenset(), "")
        return self

    def _walk(self, node, owner, key):
        if isinstance(node, dict):
            if node.get("type") == "FORECAST":
                self.forecast = True
            owner = self._owner(node) or owner
            for name, child in node.items():
                # Vé lượt tính theo quãng đường, `priceVnd: 0` trong danh sách sản phẩm chỉ là giá trị giữ chỗ.
                if name in IGNORED or name.endswith("Id") or name == "priceVnd" and node.get("singleJourney"):
                    continue
                # {"arrivalsByLine": {"BTS-01": {...}}}: khoá cũng là thực thể.
                inner = self._resolve(name) if isinstance(child, (dict, list)) else frozenset()
                self.entities |= inner
                self._walk(child, inner or owner, name)
        elif isinstance(node, list):
            self.facts.append(Fact("number", float(len(node)), owner))
            for child in node:
                self._walk(child, owner, key)
        elif isinstance(node, bool) or node is None:
            return
        elif isinstance(node, (int, float)):
            self._number(key, float(node), owner)
        else:
            self._text(str(node), owner)

    def _owner(self, node):
        found = frozenset()
        for name in ENTITY_KEYS:
            value = node.get(name)
            if isinstance(value, dict):                 # RoutePlanner.StationRef
                value = value.get("name")
            if isinstance(value, str):
                found |= self._resolve(value)
        return found

    def _resolve(self, text):
        return frozenset(code for m in self.gazetteer.mentions(text, strict=True) for code in m.codes)

    def _number(self, key, value, owner):
        name = key.lower()
        kind, scale = "number", 1
        if name.endswith("vnd") or "price" in name:
            kind = "money"
        elif name.endswith("minutes"):
            kind = "duration"
        elif name.endswith(("insec", "seconds")):
            kind, scale = "duration", 1 / 60
        elif name.endswith("km"):
            kind, scale = "distance", 1000
        elif name.endswith("meters"):
            kind = "distance"
        elif name.endswith("percent"):
            kind = "percent"
        elif "probabilit" in name or name.endswith("share"):
            kind, scale = "percent", 100
        self.facts.append(Fact(kind, value * scale, owner))
        if kind == "duration" and scale < 1:            # hàm trả giây, câu trả lời làm tròn phút
            self.facts.append(Fact(kind, float(int(value // 60)), owner))
            self.facts.append(Fact(kind, float(-(-value // 60)), owner))

    def _text(self, text, owner):
        try:
            moment = datetime.fromisoformat(text) if re.match(r"\d{4}-\d{2}-\d{2}T", text) else None
        except ValueError:
            moment = None
        if moment:
            self.facts += [Fact("time", f"{moment:%H:%M}", owner), Fact("date", (moment.year, moment.month, moment.day), owner)]
            return
        mentions = self.gazetteer.mentions(text, strict=True)
        self.entities |= {code for m in mentions for code in m.codes}
        for value in values(text, [(m.start, m.end) for m in mentions]):
            self.facts.append(Fact(value.kind, value.value, owner))

    def matching(self, value):
        """Các dữ kiện cùng loại, cùng giá trị."""
        return [f for f in self.facts if f.kind == value.kind and same(value, f.value)]


def same(value, fact):
    if value.kind == "date":                            # câu trả lời thiếu năm thì so ngày và tháng
        return value.value[1:] == fact[1:] and (value.value[0] in (None, fact[0]) or fact[0] is None)
    if isinstance(fact, float) or isinstance(fact, int):
        return abs(value.value - fact) <= max(value.tolerance, 0.5 if value.kind == "percent" else 1e-6)
    return value.value == fact
