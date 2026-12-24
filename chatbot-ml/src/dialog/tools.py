"""Các hàm nghiệp vụ bản offline: cùng tên, tham số và trạng thái với `ChatbotTools.java`, đọc bản chụp quy hoạch và
dữ liệu cố định trong configs/offline_fixture.yaml. Không gọi mạng, không đọc DB.

Khác bản Java một điểm, cần đề xuất khi đưa vào backend: `get_single_fare` trả thêm `fromStation`, `toStation`, vì câu
mẫu và AnswerVerifier cần biết giá thuộc cặp ga nào (`FareService.Quote` chỉ có id).
"""
import heapq
import math
from datetime import datetime, time, timedelta

from ..normalize.teencode import place_key

STATUS_LABEL = {"ACTIVE": "Đang khai thác", "UNDER_CONSTRUCTION": "Đang xây dựng", "INACTIVE": "Tạm ngừng khai thác",
                "PLANNED": "Quy hoạch, chưa xây dựng"}
NEAR_M = 5000
BUSINESS = {
    "get_ticket_prices": ("Danh sách loại vé đang bán và giá", {}),
    "get_single_fare": ("Giá vé lượt giữa hai ga", {"from_station": "Tên ga đi", "to_station": "Tên ga đến"}),
    "search_route": ("Tìm lộ trình giữa hai ga", {"from_station": "Tên ga đi", "to_station": "Tên ga đến"}),
    "get_next_trains": ("Các chuyến tàu sắp đến một ga", {"station": "Tên ga"}),
    "get_metro_lines": ("Danh sách tuyến metro theo quy hoạch: tuyến nào đang khai thác, đang xây, năm dự kiến; có thể lọc một tuyến",
                        {"line_name?": "Tên, số hoặc mã tuyến"}),
    "get_operation_schedule": ("Khung giờ vận hành và tần suất chuyến của tuyến đang hoạt động", {"line_name": "Tên hoặc mã tuyến"}),
    "get_service_announcements": ("Thông báo vận hành đang có hiệu lực; lọc theo tuyến hoặc ga nếu biết",
                                  {"line_name?": "Tên hoặc mã tuyến", "station_name?": "Tên ga"}),
    "get_nearby_places": ("Tiện ích và trạm xe buýt quanh một ga", {"station": "Tên ga"}),
    "find_place_and_nearest_stations": ("Xác định địa danh và tìm ga metro đang hoạt động gần nhất", {"place_name": "Địa danh"}),
    "get_my_tickets": ("Vé của người dùng đang đăng nhập", {}),
    "get_my_points": ("Điểm CPoint và hạng của người dùng đang đăng nhập", {}),
}


def meters(a, b):
    p1, p2 = math.radians(a["lat"]), math.radians(b["lat"])
    h = math.sin((p2 - p1) / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(math.radians(b["lon"] - a["lon"]) / 2) ** 2
    return 2 * 6371000 * math.asin(math.sqrt(h))


def declarations():
    """Khai báo hàm theo định dạng functionDeclarations của Gemini."""
    result = []
    for name, (description, arguments) in BUSINESS.items():
        item = {"name": name, "description": description}
        if arguments:
            item["parameters"] = {"type": "object",
                                  "properties": {k.rstrip("?"): {"type": "string", "description": v} for k, v in arguments.items()},
                                  "required": [k for k in arguments if not k.endswith("?")]}
        result.append(item)
    return result


class OfflineTools:
    def __init__(self, gazetteer, fixture, now=datetime.now):
        self.gazetteer, self.fixture, self.now = gazetteer, fixture, now
        self.edges = {}
        for line in gazetteer.lines.values():
            if not line["operating"]:
                continue
            for a, b in zip(line["stations"], line["stations"][1:]):
                km = meters(gazetteer.stations[a], gazetteer.stations[b]) * fixture["route"]["road_factor"] / 1000
                self.edges.setdefault(a, []).append((b, line["code"], km))
                self.edges.setdefault(b, []).append((a, line["code"], km))

    def execute(self, name, arguments, user_id=None):
        """`user_id` lấy từ phiên đăng nhập, không bao giờ từ tham số của mô hình (R11)."""
        if name not in BUSINESS:
            return {"status": "UNSUPPORTED_FUNCTION", "name": name}
        try:
            if name in ("get_my_tickets", "get_my_points"):
                return getattr(self, name)(user_id)
            allowed = {key.rstrip("?") for key in BUSINESS[name][1]}
            return getattr(self, name)(**{k: str(v) for k, v in (arguments or {}).items() if k in allowed and v is not None})
        except Exception:                               # như bản Java: hàm lỗi thành dữ liệu rõ ràng, không làm hỏng lượt hỏi
            return {"error": "Không lấy được dữ liệu"}

    # --- ga, tuyến ---
    def _station(self, name, argument):
        """(mã ga, None) hoặc (None, kết quả lỗi)."""
        found = self.gazetteer.find_stations(name or "")
        if not found:
            return None, {"status": "STATION_NOT_FOUND", "argument": argument, "message": "Không tìm thấy ga"}
        if len(found) > 1:
            return None, {"status": "NEEDS_CLARIFICATION", "argument": argument,
                          "stations": [{"name": self.gazetteer.name(c), "code": c} for c in found]}
        return found[0], None

    def _operating(self, code, argument):
        station = self.gazetteer.stations[code]
        if station["operating"]:
            return None
        return {"status": "STATION_NOT_OPERATING", "argument": argument, "station": station["canonical"],
                "message": "Ga này chưa được khai thác nên chưa có giá vé, lộ trình hay giờ tàu.",
                "lines": [{"name": line["name"], "number": self._number(line), **self._state(line)}
                          for line in (self.gazetteer.lines[c] for c in station["lines"])]}

    def _pair(self, start, end):
        codes = []
        for name, argument in ((start, "from_station"), (end, "to_station")):
            code, problem = self._station(name, argument)
            if problem:
                return None, problem
            codes.append(code)
        for code, argument in zip(codes, ("from_station", "to_station")):
            problem = self._operating(code, argument)
            if problem:
                return None, problem
        return codes, None

    def _line(self, name):
        found = self.gazetteer.line_matches(name)
        if not found:
            return None, {"status": "LINE_NOT_FOUND", "query": name or ""}
        if len(found) > 1:
            return None, {"status": "NEEDS_CLARIFICATION", "lines": [
                {"name": self.gazetteer.lines[c]["name"], "code": c, "number": self._number(self.gazetteer.lines[c])} for c in found]}
        return self.gazetteer.lines[found[0]], None

    @staticmethod
    def _number(line):
        return line["canonical"].removeprefix("Tuyến ")

    @staticmethod
    def _state(line):
        state = {"lineStatus": line["status"], "statusLabel": STATUS_LABEL[line["status"]]}
        if line["status"] != "ACTIVE" and line["expected_open_year"]:
            state |= {"expectedOpenYear": line["expected_open_year"],
                      "expectedOpenYearNote": "Năm dự kiến theo quy hoạch, có thể thay đổi."}
        if line["status"] == "ACTIVE" and line["opened_at"]:
            state["openedAt"] = line["opened_at"]
        return state

    def _summary(self, line):
        return {"code": line["code"], "number": self._number(line), "name": line["name"], **self._state(line),
                "stationCount": len(line["stations"])}

    def _path(self, start, end):
        """Đường ngắn nhất theo km trên các tuyến đang khai thác: [(ga, tuyến đi tới ga đó)]."""
        queue, seen = [(0.0, start, None, ())], set()
        while queue:
            km, code, line, path = heapq.heappop(queue)
            path += ((code, line),)
            if code == end:
                return km, path
            if code in seen:
                continue
            seen.add(code)
            for neighbour, via, length in self.edges.get(code, []):
                heapq.heappush(queue, (km + length, neighbour, via, path))
        return None, ()

    # --- hàm nghiệp vụ ---
    def get_ticket_prices(self):
        return self.fixture["products"]

    def get_single_fare(self, from_station=None, to_station=None):
        codes, problem = self._pair(from_station, to_station)
        if problem:
            return problem
        km, path = self._path(*codes)
        if not path:
            return {"status": "NO_ROUTE", "message": "Không tìm thấy lộ trình"}
        rule = self.fixture["fare"]
        price = max(rule["minFareVnd"], math.ceil(km * rule["farePerKmVnd"] / rule["roundingVnd"]) * rule["roundingVnd"])
        return {**rule, "fromStation": self.gazetteer.name(codes[0]), "toStation": self.gazetteer.name(codes[1]),
                "distanceKm": round(km, 3), "priceVnd": price}

    def search_route(self, from_station=None, to_station=None):
        codes, problem = self._pair(from_station, to_station)
        if problem:
            return problem
        km, path = self._path(*codes)
        if not path:
            return {"status": "NO_ROUTE", "message": "Không tìm thấy lộ trình"}
        legs, transfers, rule = [], [], self.fixture["route"]
        for (previous, _), (code, line) in zip(path, path[1:]):
            if not legs or legs[-1]["lineCode"] != line:
                if legs:
                    transfers.append({"station": {"name": self.gazetteer.name(previous)}, "fromLineCode": legs[-1]["lineCode"],
                                      "toLineCode": line, "minutes": rule["transfer_minutes"]})
                legs.append({"lineCode": line, "lineName": self.gazetteer.lines[line]["name"],
                             "from": {"name": self.gazetteer.name(previous)}, "numberOfStops": 0})
            legs[-1]["to"] = {"name": self.gazetteer.name(code)}
            legs[-1]["numberOfStops"] += 1
        minutes = math.ceil(km / rule["speed_kmh"] * 60 + (len(path) - 1) * rule["dwell_seconds"] / 60
                            + len(transfers) * rule["transfer_minutes"])
        return {"from": {"name": self.gazetteer.name(codes[0])}, "to": {"name": self.gazetteer.name(codes[1])},
                "totalDistanceKm": round(km, 3), "totalDurationMinutes": minutes, "legs": legs, "transfers": transfers,
                "transferCount": len(transfers)}

    def get_next_trains(self, station=None):
        code, problem = self._station(station, "station")
        problem = problem or self._operating(code, "station")
        if problem:
            return problem
        now, by_line = self.now(), {}
        for line in self.gazetteer.stations[code]["lines_operating"]:
            schedule = self.fixture["schedules"].get(line)
            start, end = (time.fromisoformat(schedule[k]) for k in ("serviceStartTime", "serviceEndTime")) if schedule else (None, None)
            running = bool(schedule) and start <= now.time().replace(tzinfo=None) <= end
            arrivals = []
            if running:
                headway = schedule["headwayMinutes"]
                passed = (now.hour * 60 + now.minute - start.hour * 60 - start.minute) % headway
                ends = [self.gazetteer.lines[line]["stations"][i] for i in (0, -1)]
                arrivals = [{"direction": direction, "headsignStationName": self.gazetteer.name(terminal),
                             "arrivalInSec": (headway - passed) * 60 + shift}
                            for direction, terminal, shift in (("INBOUND", ends[0], 0), ("OUTBOUND", ends[1], 120)) if terminal != code]
            by_line[line] = {"inService": running, "arrivals": arrivals}
        return {"station": self.gazetteer.name(code), "arrivalsByLine": by_line}

    def get_metro_lines(self, line_name=None):
        if (line_name or "").strip():
            line, problem = self._line(line_name)
            return problem or {"status": "AVAILABLE", "line": self._summary(line)}
        lines = list(self.gazetteer.lines.values())
        operating = sum(line["operating"] for line in lines)
        return {"status": "AVAILABLE", "totalLines": len(lines), "operatingLines": operating,
                "notOperatingLines": len(lines) - operating, "lines": [self._summary(line) for line in lines]}

    def get_operation_schedule(self, line_name=None):
        line, problem = self._line(line_name)
        if problem:
            return problem
        if not line["operating"]:
            return {"status": "LINE_NOT_ACTIVE", "line": line["name"], "number": self._number(line), **self._state(line)}
        schedule = self.fixture["schedules"].get(line["code"])
        if not schedule:
            return {"status": "NO_CURRENT_SCHEDULE", "line": line["name"], "lineCode": line["code"]}
        return {"status": "AVAILABLE", "line": line["name"], "lineCode": line["code"],
                **{k: v for k, v in schedule.items() if v is not None}, "timezone": "Asia/Ho_Chi_Minh",
                "note": "Đây là khung giờ vận hành chung của tuyến, không phải giờ tàu đầu/cuối chính xác tại từng ga."}

    def get_service_announcements(self, line_name=None, station_name=None):
        lines = set()
        if (line_name or "").strip():
            line, problem = self._line(line_name)
            if problem:
                return problem
            lines.add(line["code"])
        if (station_name or "").strip():
            code, problem = self._station(station_name, "station_name")
            if problem:
                return problem
            lines |= set(self.gazetteer.stations[code]["lines"])
        now = self.now()
        items = [{k: a[k] for k in ("title", "content", "severity", "startsAt", "endsAt")} for a in self.fixture["announcements"]
                 if (not lines or a["lineCode"] in lines)
                 and datetime.fromisoformat(a["startsAt"]) <= now <= datetime.fromisoformat(a["endsAt"])]
        return {"status": "AVAILABLE" if items else "NO_CURRENT_ANNOUNCEMENTS", "announcements": items}

    def get_nearby_places(self, station=None):
        code, problem = self._station(station, "station")
        if problem:
            return problem
        found = self.fixture["nearby"].get(code, {})
        return {"station": self.gazetteer.name(code), "facilities": found.get("facilities", []),
                "busStops": found.get("busStops", []), "distanceType": "STRAIGHT_LINE"}

    def find_place_and_nearest_stations(self, place_name=None):
        wanted = place_key(place_name or "")
        place = next((p for name, p in self.fixture["places"].items() if wanted and (place_key(name) in wanted or wanted in place_key(name))), None)
        if place is None:
            return {"status": "NOT_FOUND", "query": place_name or ""}
        near = sorted((round(meters(place, s)), code) for code, s in self.gazetteer.stations.items() if s["operating"])
        near = [{"name": self.gazetteer.name(code), "code": code, "distanceMeters": m} for m, code in near[:3] if m <= NEAR_M]
        if not near:
            return {"place": place["formatted"], "status": "NO_NEARBY_STATION",
                    "message": "Không có ga metro đang hoạt động trong bán kính 5 km"}
        return {"place": place["formatted"], "status": "RESOLVED", "distanceType": "STRAIGHT_LINE", "nearestStations": near}

    def get_my_tickets(self, user_id):
        return self.fixture["my_tickets"] if user_id else []

    def get_my_points(self, user_id):
        return self.fixture["my_points"] if user_id else {"error": "Chưa đăng nhập"}


def fixed_clock(moment):
    """Đồng hồ cố định cho test: chấp nhận chuỗi ISO có múi giờ."""
    value = datetime.fromisoformat(moment) if isinstance(moment, str) else moment
    return lambda: value


def minutes_after(moment, minutes):
    return moment + timedelta(minutes=minutes)
