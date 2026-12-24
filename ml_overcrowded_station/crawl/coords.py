"""Tọa độ ga theo quy hoạch: đối chiếu nhiều nguồn mở, chọn tọa độ đáng tin nhất cho từng ga.

Ga đang khai thác đã có tọa độ thật trong DB nên chỉ được đối chiếu, không bị đổi. Ga trên tuyến quy hoạch
(3A, 3B, 4, 4B, 5, 6...) lúc seed chỉ có tọa độ ước lượng; lệnh này tìm tọa độ tốt hơn theo thứ tự ưu tiên:

1. manual    configs/station_coords_manual.csv, người đã kiểm tra trên bản đồ, có ghi nguồn.
2. wikidata  tọa độ (P625) của mục ga thuộc Metro TP.HCM.
3. osm       ga metro (kể cả đang xây, quy hoạch) trong bản trích xuất OpenStreetMap của Geofabrik.
4. nominatim tọa độ địa danh trùng tên ga (chợ, công viên, giao lộ...). Chỉ là gần đúng: nhà ga quy hoạch
             thường nằm cạnh địa danh mang tên nó.
5. current   giữ tọa độ ước lượng hiện có.

Nguồn nào lệch quá `max_shift_m` so với tọa độ hiện có thì không tự dùng, mà đánh dấu cần duyệt (review = 1):
thường là trùng tên với nơi khác trong thành phố. Kết quả ghi ra configs/station_coords.csv; tùy chọn --sql sinh
câu UPDATE cho DB, chỉ đổi ga chưa khai thác và chỉ khi tọa độ trong DB vẫn là giá trị cũ (admin đã sửa thì giữ).
"""
import csv
import io
import json
import re
import time
import unicodedata

from . import stations
from .common import CrawlError, get, meters, path, read_csv, write_atomic

FIELDS = ["code", "name", "lines", "operating", "current_lat", "current_lon", "lat", "lon",
          "source", "source_ref", "confidence", "shift_m", "review", "note"]
MANUAL_FIELDS = ["code", "lat", "lon", "source_url", "checked_by", "checked_at", "note"]
PREFIXES = ("nha ga ", "ga metro ", "ga ", "tram ")
SUFFIXES = (" metro station", " station", " terminal")
WIKIDATA_QUERY = """
SELECT ?item ?vi ?en ?coord (GROUP_CONCAT(DISTINCT ?lineLabel; separator="|") AS ?lines) WHERE {
  VALUES ?system { %s }
  ?item (wdt:P16|wdt:P361|wdt:P81/wdt:P361|wdt:P81/wdt:P16) ?system ; wdt:P625 ?coord .
  OPTIONAL { ?item rdfs:label ?vi FILTER(LANG(?vi) = "vi") }
  OPTIONAL { ?item rdfs:label ?en FILTER(LANG(?en) = "en") }
  OPTIONAL { ?item wdt:P81 ?line . ?line rdfs:label ?lineLabel FILTER(LANG(?lineLabel) = "en") }
} GROUP BY ?item ?vi ?en ?coord
"""


# ---------- Chuẩn hóa tên ----------

def fold(text):
    """Bỏ dấu (kể cả đ), viết thường, chỉ giữ chữ-số."""
    text = (text or "").replace("đ", "d").replace("Đ", "D")
    text = "".join(c for c in unicodedata.normalize("NFD", text) if unicodedata.category(c) != "Mn").lower()
    return re.sub(r"[^a-z0-9]+", " ", text).strip()


def name_key(text):
    key = fold(text)
    for suffix in SUFFIXES:
        if key.endswith(suffix):
            key = key[: -len(suffix)]
    for prefix in PREFIXES:
        if key.startswith(prefix):
            key = key[len(prefix):]
    # "Ngã sáu/Ngã 6", "Bến xe/BX": đưa về một cách viết.
    key = re.sub(r"\bnga 6\b", "nga sau", re.sub(r"\bnga 4\b", "nga tu", key))
    return re.sub(r"\bbx\b", "ben xe", key).strip()


def edit_distance(a, b, limit=2):
    previous = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        current = [i]
        for j, cb in enumerate(b, 1):
            current.append(min(current[j - 1] + 1, previous[j] + 1, previous[j - 1] + (ca != cb)))
        if min(current) > limit:
            return limit + 1
        previous = current
    return previous[-1]


def same_name(ours, theirs):
    """Trùng tên: giống hệt, lệch 1 ký tự với tên đủ dài ("Bà Queo"/"Bà Quẹo"), hoặc tên này chứa trọn tên kia
    khi tên ngắn có từ 2 từ trở lên ("Văn Thánh" ⊂ "Công viên Văn Thánh")."""
    a, b = name_key(ours), name_key(theirs)
    if not a or not b:
        return False
    if a == b or (min(len(a), len(b)) >= 6 and edit_distance(a, b, 1) <= 1):
        return True
    short, long_ = sorted((a, b), key=len)
    return len(short.split()) >= 2 and f" {short} " in f" {long_} "


def line_numbers(labels):
    """'Line 1 (Ho Chi Minh City Metro)', 'BTS-03A', 'Tuyến 3B' → {'1', '3a', '3b'}."""
    numbers = set()
    for label in labels:
        match = re.search(r"(?:line|tuyen|bts)\W*0*(\d{1,2}[ab]?)\b", fold(label))
        if match:
            numbers.add(match.group(1))
    return numbers


# ---------- Nguồn ----------

def wikidata(config):
    settings = config["coords"]["wikidata"]
    query = WIKIDATA_QUERY % " ".join(f"wd:{q}" for q in settings["systems"])
    response = get(config, settings["url"], params={"query": query, "format": "json"})
    found = []
    for row in response.json()["results"]["bindings"]:
        match = re.match(r"Point\(([-\d.]+) ([-\d.]+)\)", row["coord"]["value"])
        if not match:
            continue
        names = [row[k]["value"] for k in ("vi", "en") if k in row]
        found.append({"names": names, "lat": float(match.group(2)), "lon": float(match.group(1)),
                      "lines": line_numbers(row.get("lines", {}).get("value", "").split("|")),
                      "ref": row["item"]["value"].rsplit("/", 1)[-1]})
    return found


def is_metro_station(tags):
    """Ga metro ở mọi trạng thái: đang chạy, đang xây (construction), quy hoạch (proposed)."""
    railway = tags.get("railway", "")
    if railway in ("station", "halt", "stop") and tags.get("station") in ("subway", "light_rail", "monorail"):
        return True
    if tags.get("public_transport") == "station" and (tags.get("subway") == "yes" or tags.get("light_rail") == "yes"):
        return True
    if tags.get("construction:railway") == "station" or tags.get("proposed:railway") == "station":
        return True
    return railway in ("construction", "proposed") and tags.get(railway) in ("station", "subway_station")


def osm_stations(file, bbox):
    """Hai lượt đọc file trích xuất: lượt 1 lấy node ga và danh sách node của way ga, lượt 2 lấy tọa độ các node
    đó để tính tâm way. Không giữ chỉ mục tọa độ của cả nước trong bộ nhớ."""
    try:
        import osmium
    except ImportError:
        raise CrawlError("Thiếu thư viện osmium: pip install -r requirements.txt") from None

    def inside(lat, lon):
        return bbox["south"] <= lat <= bbox["north"] and bbox["west"] <= lon <= bbox["east"]

    def describe(tags):
        names = [tags.get(k) for k in ("name:vi", "name", "name:en", "old_name", "alt_name") if tags.get(k)]
        railway = tags.get("railway")
        status = ("construction" if railway == "construction" or "construction:railway" in tags else
                  "proposed" if railway == "proposed" or "proposed:railway" in tags else "operating")
        return names, status

    found, ways = [], {}

    class Stations(osmium.SimpleHandler):
        def node(self, node):
            if len(node.tags) and is_metro_station(node.tags) and node.location.valid() \
                    and inside(node.location.lat, node.location.lon):
                names, status = describe(dict(node.tags))
                if names:
                    found.append({"names": names, "lat": node.location.lat, "lon": node.location.lon,
                                  "status": status, "ref": f"node/{node.id}", "lines": set()})

        def way(self, way):
            if is_metro_station(way.tags):
                names, status = describe(dict(way.tags))
                if names:
                    ways[way.id] = {"names": names, "status": status, "refs": [n.ref for n in way.nodes]}

    Stations().apply_file(str(file))
    wanted = {ref for item in ways.values() for ref in item["refs"]}
    locations = {}

    class Nodes(osmium.SimpleHandler):
        def node(self, node):
            if node.id in wanted and node.location.valid():
                locations[node.id] = (node.location.lat, node.location.lon)

    if wanted:
        Nodes().apply_file(str(file))
    for way_id, item in ways.items():
        shape = [locations[r] for r in item["refs"] if r in locations]
        if shape:
            lat, lon = sum(p[0] for p in shape) / len(shape), sum(p[1] for p in shape) / len(shape)
            if inside(lat, lon):
                found.append({"names": item["names"], "lat": lat, "lon": lon, "status": item["status"],
                              "ref": f"way/{way_id}", "lines": set()})
    return found


class Nominatim:
    """Tra địa danh, tôn trọng chính sách dùng chung: tối đa 1 yêu cầu/giây, có lưu đệm để không hỏi lại."""

    def __init__(self, config):
        self.config = config
        self.settings = config["coords"]["nominatim"]
        self.cache_file = path(config["coords"]["cache"])
        self.cache = json.loads(self.cache_file.read_text(encoding="utf-8")) if self.cache_file.exists() else {}
        self.last = 0.0

    def search(self, name):
        query = f"{name}, {self.settings['suffix']}"
        if query not in self.cache:
            wait = self.settings["min_interval_seconds"] - (time.monotonic() - self.last)
            if wait > 0:
                time.sleep(wait)
            bbox = self.config["coords"]["bbox"]
            response = get(self.config, self.settings["url"], params={
                "q": query, "format": "jsonv2", "limit": self.settings["limit"], "countrycodes": "vn",
                "accept-language": "vi", "bounded": 1,
                "viewbox": f"{bbox['west']},{bbox['north']},{bbox['east']},{bbox['south']}"})
            self.last = time.monotonic()
            self.cache[query] = [{"lat": float(r["lat"]), "lon": float(r["lon"]), "ref": f"{r['osm_type']}/{r['osm_id']}",
                                  "label": r.get("display_name", ""), "kind": f"{r.get('category')}/{r.get('type')}"}
                                 for r in response.json()]
            write_atomic(self.cache_file, json.dumps(self.cache, ensure_ascii=False, indent=1))
        return self.cache[query]


# ---------- Chọn tọa độ ----------

def candidates_for(station, wikidata_items, osm_items):
    """Mục cùng tên và không mâu thuẫn tuyến (mục ghi tuyến khác hẳn tuyến của ga thì bỏ)."""
    ours = line_numbers(station["lines"].split(";"))

    def compatible(item):
        return not item["lines"] or not ours or bool(item["lines"] & ours)

    def matches(items):
        return [i for i in items if compatible(i) and any(same_name(station["name"], n) for n in i["names"])]

    return matches(wikidata_items), matches(osm_items)


def excluded(kind, patterns):
    """kind dạng "category/type"; mẫu "boundary/*" bỏ mọi type của category đó."""
    category = kind.split("/", 1)[0]
    return any(pattern == kind or pattern == f"{category}/*" for pattern in patterns)


def nearest(station, items):
    return min(items, key=lambda i: meters(station["lat"], station["lon"], i["lat"], i["lon"]), default=None)


def decide(station, manual, wikidata_items, osm_items, geocoded, settings):
    """Một dòng kết quả cho ga. Không có nguồn nào đạt thì giữ tọa độ hiện có."""
    max_shift, agree = settings["max_shift_m"], settings["agree_m"]
    row = {"code": station["code"], "name": station["name"], "lines": station["lines"],
           "operating": int(station["operating"]), "current_lat": station["lat"], "current_lon": station["lon"],
           "review": 0, "note": ""}

    def use(lat, lon, source, ref, confidence, note=""):
        row.update(lat=round(lat, 6), lon=round(lon, 6), source=source, source_ref=ref, confidence=confidence,
                   shift_m=round(meters(station["lat"], station["lon"], lat, lon)), note=note)
        return row

    if manual:
        return use(float(manual["lat"]), float(manual["lon"]), "manual", manual.get("source_url", ""), "HIGH",
                   manual.get("note", ""))

    rejected = []
    picks = []
    for source, items in (("wikidata", wikidata_items), ("osm", osm_items)):
        item = nearest(station, items)
        if item is None:
            continue
        shift = meters(station["lat"], station["lon"], item["lat"], item["lon"])
        (picks if shift <= max_shift else rejected).append((source, item, shift))
    if picks:
        source, item, _ = picks[0]
        confidence, note = "MEDIUM", ""
        if len(picks) == 2 and meters(picks[0][1]["lat"], picks[0][1]["lon"],
                                      picks[1][1]["lat"], picks[1][1]["lon"]) <= agree:
            confidence, note = "HIGH", f"wikidata và osm khớp trong {agree} m"
        if source == "osm" and item.get("status") != "operating":
            note = (note + "; " if note else "") + f"OSM: ga {item['status']}"
        return use(item["lat"], item["lon"], source, item["ref"], confidence, note)

    nominatim = settings["nominatim"]
    place = nearest(station, [p for p in geocoded if not excluded(p["kind"], nominatim.get("exclude_kinds", []))])
    if place and meters(station["lat"], station["lon"], place["lat"], place["lon"]) <= nominatim.get(
            "max_shift_m", max_shift):
        return use(place["lat"], place["lon"], "nominatim", place["ref"], "LOW",
                   f"tọa độ địa danh {place['kind']}, không phải vị trí nhà ga đã chốt")
    if place:
        rejected.append(("nominatim", place, meters(station["lat"], station["lon"], place["lat"], place["lon"])))

    use(station["lat"], station["lon"], "current", "", "LOW", "chưa có nguồn mở nào khớp")
    elsewhere = settings.get("same_name_elsewhere_m", float("inf"))
    doubtful = [(s, i, d) for s, i, d in rejected if d <= elsewhere]
    if doubtful:
        row["review"] = 1
        row["note"] = "; ".join(f"{s} {i['ref']} lệch {round(d)} m, cần duyệt tay" for s, i, d in doubtful)
    elif rejected:
        row["note"] += "; " + "; ".join(f"{s} {i['ref']} trùng tên nhưng cách {round(d / 1000)} km, là nơi khác"
                                        for s, i, d in rejected)
    return row


def flag_collisions(rows, min_gap):
    """Hai ga khác nhau rơi gần như cùng một điểm (thường do cùng trùng một địa danh) thì cần duyệt."""
    for i, a in enumerate(rows):
        for b in rows[i + 1:]:
            if meters(a["lat"], a["lon"], b["lat"], b["lon"]) < min_gap:
                for row, other in ((a, b), (b, a)):
                    if row["source"] != "manual":
                        row["review"] = 1
                        row["note"] = (row["note"] + "; " if row["note"] else "") + \
                            f"gần ga {other['code']} dưới {min_gap} m"


def resolve(config, offline=False):
    settings = config["coords"]
    all_stations = stations.load(config, apply_coords=False)
    manual = {r["code"]: r for r in read_csv(path(settings["manual"]))} if path(settings["manual"]).exists() else {}

    wikidata_items, osm_items, notes = [], [], []
    if not offline:
        try:
            wikidata_items = wikidata(config)
        except CrawlError as error:
            notes.append(f"Bỏ qua Wikidata: {error}")
    extract = path(config["osm"]["output"]) / config["osm"]["extract"]
    if extract.exists():
        osm_items = cached_osm_stations(extract, settings)
    else:
        notes.append("Bỏ qua OSM: chưa có bản trích xuất, chạy `python -m crawl osm` trước")
    geocoder = Nominatim(config)

    rows = []
    for station in all_stations:
        wd, om = candidates_for(station, wikidata_items, osm_items)
        geocoded = []
        if not station["operating"] and station["code"] not in manual and not wd and not om:
            try:
                geocoded = geocoder.cache.get(f"{station['name']}, {settings['nominatim']['suffix']}") \
                    if offline else geocoder.search(station["name"])
            except CrawlError as error:
                notes.append(f"Nominatim lỗi với {station['name']}: {error}")
        rows.append(decide(station, manual.get(station["code"]), wd, om, geocoded or [], settings))
    flag_collisions(rows, settings["min_station_gap_m"])
    matched = {row["source_ref"] for row in rows}
    unmatched = [i for i in osm_items if i["status"] != "operating" and i["ref"] not in matched
                 and not any(same_name(s["name"], n) for s in all_stations for n in i["names"])]
    if unmatched:
        notes.append(f"OSM có {len(unmatched)} ga đang xây/quy hoạch không trùng ga nào trong DB (tuyến chưa có "
                     "trong sơ đồ quy hoạch?): " + ", ".join(i["names"][0] for i in unmatched[:12])
                     + (" ..." if len(unmatched) > 12 else ""))
    return rows, {"wikidata": len(wikidata_items), "osm": len(osm_items)}, notes


def cached_osm_stations(extract, settings):
    """Đọc ga từ file trích xuất mất vài phút, nên lưu lại; file trích xuất đổi (kích thước/thời điểm) thì đọc lại."""
    stamp = f"{extract.stat().st_size}:{int(extract.stat().st_mtime)}"
    cache = path(settings["osm_cache"]) if settings.get("osm_cache") else None
    if cache and cache.exists():
        saved = json.loads(cache.read_text(encoding="utf-8"))
        if isinstance(saved, dict) and saved.get("extract") == stamp:
            return [{**i, "lines": set(i["lines"])} for i in saved["stations"]]
    items = osm_stations(extract, settings["bbox"])
    if cache:
        write_atomic(cache, json.dumps({"extract": stamp, "stations": [{**i, "lines": sorted(i["lines"])}
                                                                        for i in items]},
                                       ensure_ascii=False, indent=1))
    return items


def to_csv(rows):
    buffer = io.StringIO()
    writer = csv.DictWriter(buffer, fieldnames=FIELDS, lineterminator="\n")
    writer.writeheader()
    writer.writerows(rows)
    return buffer.getvalue()


def sql_rows(rows):
    """Ga được dời: chưa khai thác, không cần duyệt, có nguồn tốt hơn và lệch đáng kể so với tọa độ cũ."""
    return [r for r in rows if not r["operating"] and not r["review"] and r["source"] != "current"
            and r["shift_m"] >= 1]


def to_sql(rows):
    """Migration dời tọa độ ga quy hoạch rồi tính lại quãng đường/thời gian chạy của các đoạn có đầu mút bị dời.

    - Chỉ đổi khi tọa độ trong DB vẫn là giá trị ước lượng cũ: admin đã sửa tay thì giữ.
    - Chỉ tính lại đoạn trên tuyến chưa khai thác (đường chim bay x 1,1; 60 giây/km như lúc seed ở V33).
    - Chạy lại nhiều lần không đổi gì thêm."""
    chosen = sql_rows(rows)
    header = ["-- ĐỀ XUẤT, CHƯA ÁP DỤNG. Không nằm trong Flyway (chatbot.md, \"Nguyên tắc đưa vào hoạt động\"); khi nhóm duyệt xong,",
              "-- chép thành migration V<n>__planned_station_coordinates.sql trong src/main/resources/db/migration.",
              "-- Sinh bởi `python -m crawl coords --sql` (ml_overcrowded_station). Nguồn từng ga: configs/station_coords.csv.",
              "-- Dời tọa độ ga quy hoạch về vị trí theo nguồn mở (Wikidata, OpenStreetMap, Nominatim).",
              "-- Chỉ đổi ga còn giữ tọa độ ước lượng lúc seed; ga đang khai thác không bị động tới."]
    if not chosen:
        return "\n".join(header + ["SELECT 1;  -- không có ga nào cần dời"]) + "\n"
    values = ",\n".join(
        f"    ('{r['code']}', {r['current_lat']}, {r['current_lon']}, {r['lat']}, {r['lon']})"
        for r in chosen)
    notes = "\n".join(f"--   {r['code']} {r['name']}: {r['source']} {r['source_ref']}, {r['confidence']}, "
                      f"lệch {r['shift_m']} m" for r in chosen)
    return "\n".join(header) + f"""
--
{notes}

CREATE TEMP TABLE coord_fix (
    code    VARCHAR(20) PRIMARY KEY,
    old_lat DECIMAL(10,7) NOT NULL,
    old_lon DECIMAL(10,7) NOT NULL,
    new_lat DECIMAL(10,7) NOT NULL,
    new_lon DECIMAL(10,7) NOT NULL
) ON COMMIT DROP;

INSERT INTO coord_fix (code, old_lat, old_lon, new_lat, new_lon) VALUES
{values};

CREATE TEMP TABLE coord_moved (station_id BIGINT PRIMARY KEY) ON COMMIT DROP;

WITH moved AS (
    UPDATE station s
    SET latitude = f.new_lat, longitude = f.new_lon
    FROM coord_fix f
    WHERE s.code = f.code AND s.latitude = f.old_lat AND s.longitude = f.old_lon
    RETURNING s.id
)
INSERT INTO coord_moved (station_id) SELECT id FROM moved;

WITH segment AS (
    SELECT ls.id, ls.station_id, ml.status,
           LAG(ls.station_id) OVER w AS prev_station_id,
           ROUND((2 * 6371 * ASIN(SQRT(
               POWER(SIN(RADIANS(s.latitude - LAG(s.latitude) OVER w) / 2), 2)
               + COS(RADIANS(LAG(s.latitude) OVER w)) * COS(RADIANS(s.latitude))
                 * POWER(SIN(RADIANS(s.longitude - LAG(s.longitude) OVER w) / 2), 2)
           )) * 1.1)::NUMERIC, 3) AS distance_km
    FROM line_station ls
    JOIN metro_line ml ON ml.id = ls.line_id
    JOIN station s ON s.id = ls.station_id
    WINDOW w AS (PARTITION BY ls.line_id ORDER BY ls.station_order)
)
UPDATE line_station ls
SET distance_from_prev_km = segment.distance_km,
    travel_time_from_prev_seconds = ROUND(segment.distance_km * 60)::INT
FROM segment
WHERE ls.id = segment.id
  AND segment.prev_station_id IS NOT NULL
  AND segment.status <> 'ACTIVE'
  AND (segment.station_id IN (SELECT station_id FROM coord_moved)
       OR segment.prev_station_id IN (SELECT station_id FROM coord_moved));
"""


def run(config, offline=False, sql=None):
    rows, counts, notes = resolve(config, offline)
    # Chạy offline thiếu Wikidata: ghi ra file thử, không đè kết quả đầy đủ mà các lệnh khác đang dùng.
    output = path(config["coords"]["offline_output"] if offline else config["coords"]["output"])
    write_atomic(output, to_csv(rows))
    for note in notes:
        print(note)
    print(f"Nguồn: {counts['wikidata']} ga trên Wikidata, {counts['osm']} ga metro trong OSM")
    by_source = {}
    for row in rows:
        by_source[row["source"]] = by_source.get(row["source"], 0) + 1
    print("Tọa độ theo nguồn: " + ", ".join(f"{k}={v}" for k, v in sorted(by_source.items())))
    review = [r for r in rows if r["review"]]
    print(f"Đã ghi {output.relative_to(path('.'))}: {len(rows)} ga, {len(review)} ga cần duyệt tay")
    for row in review:
        print(f"  {row['code']} {row['name']}: {row['note']}")
    if sql and offline:
        print("Bỏ qua --sql khi chạy --offline: đề xuất phải dựng từ đủ nguồn")
    elif sql:
        target = path(sql)
        write_atomic(target, to_sql(rows))
        print(f"Đã ghi câu UPDATE vào {sql}")
