"""Định tuyến bằng từ khoá khi không có Gemini (`IntentToolRouter` của spec B mục 5.8)."""
import re
from dataclasses import dataclass, field

from ..normalize.teencode import question_key
from ..normalize.typo import correct, words_in


@dataclass(frozen=True)
class Route:
    tool: str                                       # hàm nghiệp vụ, hoặc ask_clarification / decline
    arguments: dict = field(default_factory=dict)


def has(key, *phrases):
    return any(re.search(rf"\b{p}\b", key) for p in phrases)


# Bỏ dấu thì "tôi" và "tới" giống hệt nhau: "vé tới Thủ Đức" không phải "vé tôi". Nên câu có nhắc ga thì chỉ nhận khi có "của".
OWN = r"cua (?:toi|minh|em|tui)"
MINE = r"(?:cua )?(?:toi|minh|em|tui)"
# Hỏi đông/kẹt: chưa có dữ liệu dự báo nên phải nói chưa có thông tin, không được đoán (spec B mục 9).
FORECAST = (r"ket xe", r"tac duong", r"un tac", r"ket khong", r"co ket", r"ket ko", r"dong khong", r"co dong", r"dong nguoi",
            r"dong khach", r"dong duc", r"vang khong", r"tinh hinh giao thong", r"duong .{0,20}ket")


# Câu hỏi về quy định, cách dùng: để kho tri thức trả lời, dù có chữ "vé", "giá", "điểm".
KNOWLEDGE = (r"giam gia", r"giam tien", r"uu dai", r"hoan (?:tien|ve|lai|khong|duoc)", r"tra lai", r"lay lai tien", r"huy don", r"chuyen khoan", r"thanh toan",
             r"kich hoat", r"hieu luc", r"thoi han", r"han su dung", r"dung (?:diem|duoc|trong)", r"doi (?:diem|duoc|y|cpoint)", r"doi .{0,12}lay", r"cach mua", r"huong dan mua",
             r"mua ve (?:tren|nhu the nao|the nao|online)", r"dat ve", r"xac thuc", r"het han luc nao", r"mua nham", r"tru tien", r"chua nhan")
LEAD = re.compile(r"^(?:(?:ad|ban|bot|admin|shop) oi|alo|cho (?:toi|minh|em)? ?hoi|xin hoi|tu|toi|den|muon (?:di|den|toi))\s+")
PLACE = (re.compile(r"^(.{3,80}?) (?:o )?(?:gan|canh) (?:ga|tram)(?: metro)? nao\b"), re.compile(r"^(.{3,80}?) (?:thi )?(?:xuong|di|dung) (?:o )?ga nao\b"),
         re.compile(r"\bga(?: metro)? nao (?:o )?gan (?!day|nhat$|toi\b|minh\b)(.{3,80}?)(?: nhat)?$"))


# Từ hay gặp trong câu hỏi, để sửa lỗi gõ. Tên ga, tuyến lấy thêm từ D3.
COMMON = set("tuyen metro nhieu tien thang tuan chuyen phut khong hoat dong thong tin truoc muon duong trinh diem nguoi khach".split())


class Router:
    def __init__(self, gazetteer):
        self.gazetteer = gazetteer
        self.vocabulary = COMMON | words_in(KNOWLEDGE) | {w for alias in gazetteer.aliases for w in alias.split() if len(w) >= 4}

    def route(self, question):
        # Mở rộng viết tắt trước rồi mới tìm tên, để "bx suoi tien", "dhqg" thành tên đầy đủ.
        key = correct(question_key(question), self.vocabulary)
        mentions = self.gazetteer.mentions(key)
        stations = [m for m in mentions if m.kind == "station"]
        lines = [m for m in mentions if m.kind == "line"]
        names = list(dict.fromkeys(self.gazetteer.name(m.codes[0]) for m in stations))
        # Từ khoá chỉ xét phần ngoài tên ga: "gia" trong "Đại học Quốc gia" không phải hỏi giá, "vệ sinh" không phải vé.
        rest = key
        for m in stations:
            rest = rest[:m.start] + "_" * (m.end - m.start) + rest[m.end:]
        rest = rest.replace("ve sinh", "vs")

        if has(rest, *FORECAST):
            return Route("decline", {"reason": "no_data"})
        place = self._place(key, names)
        if place:
            return Route("find_place_and_nearest_stations", {"place_name": place})
        if not names and not has(rest, rf"ve {OWN}") and has(rest, *KNOWLEDGE):
            return None
        mine = OWN if names else MINE
        if has(rest, rf"ve {mine}", rf"ve .{{0,12}}{mine} (?:con|het)", r"ve (?:toi |minh )?da mua", r"ve con han") or not names and has(
                rest, rf"{MINE} (?:con|co|dang co) (?:may |bao nhieu |nhung )?ve"):
            return Route("get_my_tickets")
        if has(rest, rf"diem .{{0,20}}{mine}") or not names and (has(rest, rf"{MINE} .{{0,20}}(?:diem|cpoint)") or has(
                rest, "cpoint", "diem thuong") and has(rest, "bao nhieu", "so du", "hang")):
            return Route("get_my_points")
        if len(names) >= 2:
            start, end = self._direction(key, stations)
            asks_route = has(rest, "di the nao", "di nhu the nao", "di sao", "the nao", "lo trinh", "chi duong", "bao nhieu phut", "bao nhieu ga", "chuyen tuyen", "bao lau")
            asks_fare = has(rest, "gia", "tien", "ve", "ton", "phi", "bao nhieu")
            return Route("get_single_fare" if asks_fare and not (asks_route and not has(rest, "gia", "tien")) else "search_route",
                         {"from_station": start, "to_station": end})
        if has(rest, "thong bao", "su co", "gian doan", "tam ngung", "ngung chay", "ngung hoat dong", "bao tri"):
            arguments = {"line_name": self._line(lines[0])} if lines else {"station_name": names[0]} if names else {}
            return Route("get_service_announcements", arguments)
        if names:
            return self._one_station(rest, names[0], stations[0])
        hours = has(rest, "may gio", "chay tu", "tan suat", "bao nhieu phut", "gio chay", "gio hoat dong", "gio van hanh", "lich chay", "mo cua", "dong cua",
                    "chuyen cuoi", "chuyen dau", "may phut")
        if lines:
            return Route("get_operation_schedule" if hours else "get_metro_lines", {"line_name": self._line(lines[0])})
        if has(rest, "may tuyen", "bao nhieu tuyen", "tuyen nao", "cac tuyen", "danh sach tuyen", "nhung tuyen"):
            return Route("get_metro_lines")
        if has(rest, "ve") and has(rest, "gia", "bao nhieu", "loai", "bang gia", "tien"):
            return Route("get_ticket_prices")
        if has(rest, "tau", "chuyen") and has(rest, "may phut", "sap den", "tiep theo", "bao lau", "khi nao den", "khi nao co"):
            return Route("ask_clarification", {"missing": "station"})
        if hours and has(rest, "metro", "tau", "tuyen"):
            return Route("ask_clarification", {"missing": "line"})
        if has(rest, "lo trinh", "di nhu the nao", "di the nao", "chi duong"):
            return Route("ask_clarification", {"missing": "from_station"})
        return None

    def _place(self, key, names):
        """"X gần ga nào": X là địa danh. X đúng bằng tên ga thì để nhánh một ga xử lý; "chợ Bến Thành" vẫn là địa danh."""
        for pattern in PLACE:
            match = pattern.search(key)
            if match:
                place = match[1]
                while LEAD.match(place):
                    place = LEAD.sub("", place)
                place = re.sub(r" thi$", "", place)
                return None if place in (question_key(n) for n in names) else place
        return None

    def _one_station(self, rest, name, mention):
        before = rest[:mention.start].split()[-3:]
        if has(rest, "gan", "xe buyt", "bus", "tien ich", "quanh", "bai xe", "gui xe", "atm", "nha vs", "xung quanh"):
            return Route("get_nearby_places", {"station": name})
        if has(rest, "di tu", "chi duong", "lo trinh"):
            return Route("ask_clarification", {"missing": "to_station" if "tu" in before else "from_station"})
        if has(rest, "tau", "chuyen", "may phut", "bao lau", "thuoc tuyen", "tuyen nao", "hoat dong chua", "khai thac chua", "mo cua chua", "khi nao"):
            return Route("get_next_trains", {"station": name})
        if has(rest, "gia", "tien", "ve", "lo trinh", "nhu the nao", "the nao", "cach di", "lam sao", "muon di", "muon den", "muon toi"):
            return Route("ask_clarification", {"missing": "to_station" if "tu" in before else "from_station"})
        return None

    def _line(self, mention):
        """Tuyến rõ ràng thì gửi mã; "tuyến 3" (3A hay 3B) thì gửi số để hàm hỏi lại."""
        if len(mention.codes) == 1:
            return mention.codes[0]
        return "tuyến " + re.sub(r"\D", "", self.gazetteer.numbers[mention.codes[0]])

    def _direction(self, key, stations):
        """"từ X đến Y"; "đến Y từ X"; không rõ thì theo thứ tự xuất hiện."""
        first, second = stations[0], next(m for m in stations if m.codes != stations[0].codes)
        before = lambda m: key[:m.start].split()[-3:]
        if "tu" in before(second) and "tu" not in before(first):
            first, second = second, first
        return self.gazetteer.name(first.codes[0]), self.gazetteer.name(second.codes[0])
