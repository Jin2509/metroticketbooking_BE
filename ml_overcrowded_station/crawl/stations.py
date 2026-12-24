"""Danh sách ga và tuyến theo sơ đồ tổng quát quy hoạch: lấy từ API công khai của backend
(`/api/v1/public/map/master-plan`), lưu bản chụp để dùng khi backend tắt.

Dữ liệu gồm mọi tuyến của quy hoạch, kể cả tuyến chưa khai thác, để mô hình học trên toàn mạng lưới
tương lai. Cột `operating` cho biết ga/tuyến đã khai thác hay chưa, nên lọc được khi cần.
"""
import csv
import io
import json

from .common import CrawlError, get, path, read_csv, write_atomic

FIELDS = ["code", "name", "lat", "lon", "lines", "lines_operating", "operating", "is_terminal", "is_interchange"]
LINE_FIELDS = ["code", "line_number", "name", "status", "operating", "color_hex", "station_count", "length_km",
               "planned_length_km", "planned_station_count", "expected_open_year", "opened_at"]


def refresh(config, from_file=None):
    """Cập nhật bản chụp ga và tuyến. `from_file`: đọc JSON đã lưu thay vì gọi backend."""
    settings = config["stations"]
    if from_file:
        network = json.loads(path(from_file).read_text(encoding="utf-8"))
    else:
        network = get(config, settings["api_url"], max_attempts=1).json()
    rows = to_rows(network)
    if not rows:
        raise CrawlError("API không trả về ga ACTIVE nào, giữ nguyên bản chụp cũ")
    known = {row["code"] for row in load(config)} if path(settings["snapshot"]).exists() else set()
    write_atomic(path(settings["snapshot"]), to_csv(FIELDS, rows))
    lines = to_line_rows(network)
    if settings.get("lines_snapshot"):
        write_atomic(path(settings["lines_snapshot"]), to_csv(LINE_FIELDS, lines))
    added = [row["code"] for row in rows if row["code"] not in known]
    operating = sum(1 for line in lines if line["operating"])
    print(f"Đã lưu {len(rows)} ga, {len(lines)} tuyến ({operating} đang khai thác, "
          f"{len(lines) - operating} quy hoạch). Ga mới: {', '.join(added) or 'không có'}")


def to_csv(fields, rows):
    buffer = io.StringIO()
    writer = csv.DictWriter(buffer, fields, lineterminator="\n")
    writer.writeheader()
    writer.writerows(rows)
    return buffer.getvalue()


def is_operating(line):
    """API cũ (`/map/network`) chưa có cờ `operating`: suy ra từ trạng thái."""
    return bool(line.get("operating", line.get("status", "ACTIVE") == "ACTIVE"))


def to_rows(network):
    operating_codes = {line.get("code") for line in network["lines"] if is_operating(line)}
    terminals = set()
    for line in network["lines"]:
        stops = sorted(line["stops"], key=lambda stop: stop["order"])
        if stops:
            terminals.update({stops[0]["stationCode"], stops[-1]["stationCode"]})
    rows = []
    for s in sorted(network["stations"], key=lambda s: s["code"]):
        if s["status"] != "ACTIVE":
            continue
        served = s.get("operatingLineCodes")
        if served is None:
            served = [code for code in s["lineCodes"] if code in operating_codes]
        rows.append({"code": s["code"], "name": s["name"], "lat": s["latitude"], "lon": s["longitude"],
                     "lines": ";".join(s["lineCodes"]), "lines_operating": ";".join(served),
                     "operating": int(bool(served)), "is_terminal": int(s["code"] in terminals),
                     "is_interchange": int(s["interchange"])})
    return rows


def to_line_rows(network):
    def value(line, key):
        item = line.get(key)
        return "" if item is None else item

    return [{"code": line.get("code", ""), "line_number": value(line, "lineNumber"), "name": line.get("name", ""),
             "status": line.get("status", ""), "operating": int(is_operating(line)),
             "color_hex": value(line, "colorHex"), "station_count": line.get("stationCount", len(line["stops"])),
             "length_km": value(line, "totalDistanceKm"), "planned_length_km": value(line, "plannedLengthKm"),
             "planned_station_count": value(line, "plannedStationCount"),
             "expected_open_year": value(line, "expectedOpenYear"), "opened_at": value(line, "openedAt")}
            for line in network["lines"]]


def load(config, apply_coords=True):
    """Ga từ bản chụp. Ga có tọa độ đã đối chiếu (configs/station_coords.csv, lệnh `coords`) mà không cần duyệt
    thì dùng tọa độ đó, để đặc trưng vị trí và điểm đo của ga quy hoạch không dựa trên số ước lượng."""
    resolved = {}
    file = config["stations"].get("coords")
    if apply_coords and file and path(file).exists():
        resolved = {r["code"]: r for r in read_csv(path(file))
                    if r["review"] == "0" and r["source"] != "current"}
    result = []
    for row in read_csv(path(config["stations"]["snapshot"])):
        better = resolved.get(row["code"])
        result.append({**row, "lat": float(better["lat"] if better else row["lat"]),
                       "lon": float(better["lon"] if better else row["lon"]),
                       "coord_source": better["source"] if better else "snapshot",
                       "operating": row.get("operating", "1") == "1"})
    return result


def load_lines(config):
    file = config["stations"].get("lines_snapshot")
    if not file or not path(file).exists():
        return []
    return [{**row, "operating": row["operating"] == "1"} for row in read_csv(path(file))]


def traffic_points(config, operating_only=False):
    """Điểm đo chọn tay; ga chưa có điểm nào thì đo ngay tại tọa độ ga, nên ga mới luôn được đo.
    Ga trên tuyến quy hoạch cũng được đo (trừ khi `operating_only`) để có dữ liệu nền trước khi tuyến khai thác."""
    chosen = {}
    for row in read_csv(path(config["stations"]["traffic_points"])):
        chosen.setdefault(row["station_code"], []).append(
            {"station": row["station_code"], "name": row["name"], "lat": float(row["lat"]), "lon": float(row["lon"])})
    points = []
    for station in load(config):
        if operating_only and not station["operating"]:
            continue
        points += chosen.get(station["code"]) or [
            {"station": station["code"], "name": station["name"], "lat": station["lat"], "lon": station["lon"]}]
    return points
