"""D7b: đo tốc độ và sự cố hiện tại bằng TomTom. Gọi mỗi 15 phút bằng cron; module tự biết lúc nào cần đo."""
import fcntl
import json
from contextlib import contextmanager
from datetime import datetime, time, timedelta
from zoneinfo import ZoneInfo

from . import stations
from .common import CrawlError, get, path, secret, write_atomic


def slots(settings, window):
    """Các mốc đo trong ngày, dạng "HH:MM"."""
    start, end = time.fromisoformat(window["start"]), time.fromisoformat(window["end"])
    current, result = datetime.combine(datetime.min, start), []
    while current.time() < end:
        label = current.strftime("%H:%M")
        if label not in settings["skip_slots"]:
            result.append(label)
        current += timedelta(minutes=settings["interval_minutes"])
    return result


def due_slot(now, settings, window):
    """Mốc đang diễn ra, hoặc None nếu ngoài giờ đo."""
    minute = now.hour * 60 + now.minute
    minute -= minute % settings["interval_minutes"]
    label = f"{minute // 60:02d}:{minute % 60:02d}"
    return label if label in slots(settings, window) else None


def budget(now, used_this_month, settings, window):
    """Số request được dùng trong mốc này: chia đều phần còn lại của tháng cho các mốc còn lại."""
    daily = slots(settings, window)
    next_month = (now.replace(day=1) + timedelta(days=32)).replace(day=1)
    full_days = (next_month.date() - now.date()).days - 1
    current = due_slot(now, settings, window)
    remaining_slots = full_days * len(daily) + sum(1 for slot in daily if slot >= current)
    return max(0, settings["monthly_limit"] - used_this_month) // remaining_slots


@contextmanager
def quota_state(config):
    """Bộ đếm hạn mức, khóa file để hai tiến trình cron không chạy chồng nhau."""
    file = path(config["tomtom"]["quota_file"])
    file.parent.mkdir(parents=True, exist_ok=True)
    with file.with_suffix(".lock").open("w") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise CrawlError("Một lượt đo khác đang chạy") from None
        state = json.loads(file.read_text()) if file.exists() else {}
        try:
            yield state
        finally:
            write_atomic(file, json.dumps(state, indent=2))


def run(config, dry_run=False, now=None):
    settings = config["tomtom"]
    now = now or datetime.now(ZoneInfo(config["timezone"]))
    points = stations.traffic_points(config, operating_only=not settings.get("include_planned_stations", True))
    if dry_run:
        plan(now, settings, points)
        return
    if not (settings["enabled"] and settings["terms_reviewed_by"] and settings["terms_reviewed_at"]):
        raise CrawlError("TomTom đang tắt. Đọc điều khoản, rồi điền enabled, terms_reviewed_by và "
                         "terms_reviewed_at trong configs/crawl.yaml")
    key = secret("TOMTOM_API_KEY")
    with quota_state(config) as state:
        for kind, measure in (("flow", measure_flow), ("incidents", measure_incidents)):
            part = settings[kind]
            slot = due_slot(now, part, settings["window"])
            counter = state.setdefault(kind, {})
            stamp = f"{now:%Y-%m-%d} {slot}"
            if slot is None or counter.get("last_slot") == stamp:
                continue
            if counter.get("month") != f"{now:%Y-%m}":
                counter.update(month=f"{now:%Y-%m}", used=0)
            allowed = budget(now, counter["used"], part, settings["window"])
            counter["last_slot"] = stamp
            rows = measure(config, part, key, points, allowed, counter)
            append(path(part["output"]) / f"{now:%Y-%m-%d}.jsonl", rows, now, slot)
            failed = sum(1 for row in rows if "error" in row)
            print(f"{kind} {stamp}: {len(rows)} lượt đo, {failed} lỗi, đã dùng {counter['used']}/{part['monthly_limit']}")


def measure_flow(config, part, key, points, allowed, counter):
    """Thiếu hạn mức thì ưu tiên điểm lâu chưa đo nhất, để mọi ga đều có dữ liệu."""
    last = counter.setdefault("last_measured", {})
    point_id = lambda p: f"{p['station']}@{p['lat']},{p['lon']}"
    rows = []
    for point in sorted(points, key=lambda p: last.get(point_id(p), ""))[:allowed]:
        row = {"station": point["station"], "point": point["name"], "lat": point["lat"], "lon": point["lon"]}
        last[point_id(point)] = counter["last_slot"]
        rows.append({**row, **call(config, part["url"], counter, {
            "point": f"{point['lat']},{point['lon']}", "unit": "KMPH", "key": key})})
    return rows


def measure_incidents(config, part, key, points, allowed, counter):
    if allowed < 1:
        return []
    margin = part["bbox_margin_degrees"]
    lats, lons = [p["lat"] for p in points], [p["lon"] for p in points]
    bbox = (min(lons) - margin, min(lats) - margin, max(lons) + margin, max(lats) + margin)
    return [call(config, part["url"], counter, {
        "bbox": ",".join(f"{v:.5f}" for v in bbox), "fields": part["fields"], "language": part["language"], "key": key})]


def call(config, url, counter, params):
    """Một điểm lỗi không làm hỏng cả lượt đo. Không thử lại, vì mỗi lần thử đều tính vào hạn mức."""
    counter["used"] += 1
    try:
        return {"data": get(config, url, params, max_attempts=1).json()}
    except (CrawlError, ValueError) as error:
        return {"error": str(error)}


def append(file, rows, now, slot):
    if not rows:
        return
    file.parent.mkdir(parents=True, exist_ok=True)
    with file.open("a", encoding="utf-8") as out:
        for row in rows:
            out.write(json.dumps({"observed_at": now.isoformat(timespec="seconds"), "slot": slot,
                                  "provider": "TOMTOM", **row}, ensure_ascii=False) + "\n")


def plan(now, settings, points):
    for kind, per_slot in (("flow", len(points)), ("incidents", 1)):
        part = settings[kind]
        count = len(slots(part, settings["window"]))
        monthly = count * per_slot * 31
        note = "trong hạn mức" if monthly <= part["monthly_limit"] else "VƯỢT, sẽ luân phiên các điểm"
        print(f"{kind}: {count} mốc/ngày × {per_slot} request = {count * per_slot}/ngày, "
              f"{monthly:,}/tháng 31 ngày, giới hạn {part['monthly_limit']:,} ({note}); "
              f"mốc hiện tại: {due_slot(now, part, settings['window']) or 'ngoài giờ đo'}")
