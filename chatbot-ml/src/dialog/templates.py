"""Câu mẫu cho mọi hàm và mọi trạng thái. Dùng khi kết quả đã đủ để trả lời, khi câu của mô hình không đạt kiểm tra,
và khi không có Gemini. Câu mẫu chỉ ghép giá trị có trong kết quả hàm."""
import math

FINAL_STATUSES = {"NEEDS_CLARIFICATION", "STATION_NOT_FOUND", "LINE_NOT_FOUND", "NOT_FOUND", "STATION_NOT_OPERATING", "LINE_NOT_ACTIVE",
                  "NO_ROUTE", "NO_LINE", "NO_NEARBY_STATION", "NO_CURRENT_SCHEDULE", "NO_CURRENT_ANNOUNCEMENTS",
                  "UNSUPPORTED_FUNCTION"}
ASK = {"station": "Bạn muốn hỏi ga nào?", "from_station": "Bạn đi từ ga nào?", "to_station": "Bạn muốn đến ga nào?",
       "line": "Bạn muốn hỏi tuyến metro nào?", "time": "Bạn muốn hỏi vào thời điểm nào?",
       "place": "Bạn cho mình biết tên địa danh hoặc địa chỉ cụ thể nhé.", "other": "Bạn nói rõ hơn giúp mình câu hỏi này nhé."}
CLARIFYING = {"NEEDS_CLARIFICATION"}


def money(value):
    return f"{int(value):,}".replace(",", ".") + "đ"


def km(value):
    return f"{value:.1f}".replace(".", ",") + " km"


def status_of(result):
    return result.get("status") if isinstance(result, dict) else None


def is_final(result):
    """Kết quả tự nó đã là câu trả lời: hỏi lại, không tìm thấy, chưa khai thác, rỗng, lỗi."""
    if isinstance(result, dict):
        return "error" in result or status_of(result) in FINAL_STATUSES or bool(result) and not any(
            result[k] for k in ("facilities", "busStops") if k in result) and "facilities" in result
    return result == []


class Templates:
    def __init__(self, rules):
        self.replies = rules["replies"]

    def clarify(self, missing):
        return ASK.get(missing, ASK["other"])

    def decline(self, reason):
        return self.replies["unsafe" if reason in ("unsafe", "other_account") else
                            "out_of_scope" if reason == "out_of_scope" else "no_data"]

    def knowledge(self, entries):
        """Nguyên văn câu đã duyệt, kèm mã tri thức (R9)."""
        return "\n\n".join(f"{e['answer']}\n(Nguồn: {e['code']})" for e in entries)

    def render(self, tool, result):
        if isinstance(result, dict) and "error" in result:
            return self.replies["tool_error"]
        status = status_of(result)
        if status in FINAL_STATUSES:
            return self._status(status, result)
        if not result:
            return self.replies["empty_list"]
        return getattr(self, "_" + tool, lambda _: self.replies["no_data"])(result)

    def _status(self, status, result):
        if status == "NEEDS_CLARIFICATION":
            if "stations" in result:
                return "Mình tìm thấy nhiều ga phù hợp:\n" + bullets(s["name"] for s in result["stations"]) + "\nBạn muốn hỏi ga nào?"
            return "Mình tìm thấy nhiều tuyến phù hợp:\n" + bullets(line_label(x) for x in result["lines"]) + "\nBạn muốn hỏi tuyến nào?"
        if status == "STATION_NOT_FOUND":
            return "Mình không tìm thấy ga này trong hệ thống. Bạn kiểm tra và nhập lại tên ga giúp mình nhé."
        if status == "LINE_NOT_FOUND":
            return "Mình không tìm thấy tuyến này trong hệ thống. Bạn nhập lại số hoặc tên tuyến giúp mình nhé."
        if status == "NOT_FOUND":
            return "Mình không tìm thấy địa danh này. Bạn thử nhập tên đầy đủ hoặc địa chỉ nhé."
        if status == "STATION_NOT_OPERATING":
            lines = "; ".join(f"{line_label(x)}: {state(x)}" for x in result["lines"])
            return f"Ga {result['station']} chưa đi vào khai thác nên chưa có giá vé, lộ trình hay giờ tàu. {lines}."
        if status == "LINE_NOT_ACTIVE":
            label = line_label({"number": result.get("number"), "name": result["line"]})
            return f"{label} chưa đi vào khai thác nên chưa có giá vé, lộ trình hay giờ tàu. Trạng thái: {state(result)}."
        if status == "UNSUPPORTED_FUNCTION":
            return self.replies["tool_error"]
        return {"NO_ROUTE": "Hệ thống chưa ghi nhận lộ trình nào giữa hai ga này.",
                "NO_LINE": "Hệ thống chưa ghi nhận tuyến nào đi qua ga này.",
                "NO_NEARBY_STATION": "Hệ thống chưa ghi nhận ga metro đang hoạt động nào gần địa danh này.",
                "NO_CURRENT_SCHEDULE": "Hệ thống chưa ghi nhận lịch vận hành đang hiệu lực của tuyến này.",
                "NO_CURRENT_ANNOUNCEMENTS": "Hệ thống chưa ghi nhận thông báo vận hành nào phù hợp đang có hiệu lực."}[status]

    def _get_ticket_prices(self, products):
        return "Các loại vé đang bán:\n" + bullets(
            f"{p['name']}: " + ("tính theo quãng đường" if p.get("singleJourney") else money(p["priceVnd"])) for p in products)

    def _get_single_fare(self, fare):
        return (f"Vé lượt từ ga {fare['fromStation']} đến ga {fare['toStation']} giá {money(fare['priceVnd'])}, "
                f"quãng đường khoảng {km(fare['distanceKm'])}.")

    def _search_route(self, route):
        steps = [f"Đi {leg['lineCode']} ({leg['lineName']}) từ ga {leg['from']['name']} đến ga {leg['to']['name']}, "
                 f"qua {leg['numberOfStops']} chặng" for leg in route["legs"]]
        if not steps:
            return "Ga đi và ga đến trùng nhau. Bạn cho mình biết ga đến khác nhé."
        change = f", chuyển tuyến {route['transferCount']} lần" if route["transferCount"] else ", không phải chuyển tuyến"
        return (f"Lộ trình từ ga {route['from']['name']} đến ga {route['to']['name']}{change}:\n{bullets(steps)}\n"
                f"Tổng cộng khoảng {km(route['totalDistanceKm'])}, {route['totalDurationMinutes']} phút.")

    def _get_next_trains(self, result):
        lines = []
        for code, item in result["arrivalsByLine"].items():
            if not item["arrivals"]:
                lines.append(f"{code}: hệ thống chưa ghi nhận chuyến sắp đến")
            lines += [f"{code} hướng {a['headsignStationName']}: khoảng {max(1, math.ceil(a['arrivalInSec'] / 60))} phút nữa"
                      for a in item["arrivals"]]
        return f"Các chuyến sắp đến ga {result['station']}:\n{bullets(lines)}"

    def _get_metro_lines(self, result):
        if "line" in result:
            line = result["line"]
            return f"{line_label(line)} có {line['stationCount']} ga. Trạng thái: {state(line)}."
        return (f"Theo quy hoạch có {result['totalLines']} tuyến metro, trong đó {result['operatingLines']} tuyến đang khai thác:\n"
                + bullets(f"{line_label(x)}: {state(x)}" for x in result["lines"]))

    def _get_operation_schedule(self, result):
        return (f"Tuyến {result['line']} hoạt động từ {result['serviceStartTime']} đến {result['serviceEndTime']}, "
                f"trung bình {result['headwayMinutes']} phút một chuyến. Đây là khung giờ chung của tuyến, "
                "không phải giờ tàu đầu hay cuối tại từng ga.")

    def _get_service_announcements(self, result):
        return "Thông báo đang có hiệu lực:\n" + bullets(f"{a['title']}: {a['content']}" for a in result["announcements"])

    def _get_nearby_places(self, result):
        parts = []
        for key, title in (("facilities", "Tiện ích"), ("busStops", "Trạm xe buýt")):
            items = result.get(key)
            if items == "UNAVAILABLE":
                parts.append(f"{title}: tạm thời chưa lấy được dữ liệu")
            elif not items:
                parts.append(f"{title}: hệ thống chưa ghi nhận")
            else:
                parts += [f"{title}: {x['name']}, cách {round(x['distanceMeters'])} m" for x in items]
        return f"Quanh ga {result['station']} (khoảng cách đường thẳng):\n{bullets(parts)}"

    def _find_place_and_nearest_stations(self, result):
        return f"Ga metro đang hoạt động gần {result['place']} (khoảng cách đường thẳng):\n" + bullets(
            f"Ga {s['name']}: {s['distanceMeters']} m" for s in result["nearestStations"])

    def _get_my_tickets(self, tickets):
        return "Vé của bạn:\n" + bullets(
            f"{t['product']} ({t['status']}), hiệu lực đến {t['validUntil'][8:10]}/{t['validUntil'][5:7]}/{t['validUntil'][:4]}" for t in tickets)

    def _get_my_points(self, result):
        return f"Bạn đang có {result['pointsBalance']} điểm CPoint, hạng {result['tier']['name']}."


def bullets(items):
    return "\n".join(f"- {item}" for item in items)


def line_label(line):
    return f"Tuyến {line['number']} ({line['name']})" if line.get("number") else f"Tuyến {line['name']}"


def state(line):
    text = line["statusLabel"].lower()
    if line.get("expectedOpenYear"):
        text += f", dự kiến năm {line['expectedOpenYear']} (có thể thay đổi)"
    return text
