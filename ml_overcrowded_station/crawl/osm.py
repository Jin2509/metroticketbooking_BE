"""F1: đếm đường và tiện ích quanh từng ga từ bản trích xuất OpenStreetMap."""
import json
from collections import Counter

from . import stations
from .common import CrawlError, download, meters, path, record, write_atomic


def fetch(config, force=False):
    settings = config["osm"]
    folder = path(settings["output"])
    target = folder / settings["extract"]
    if target.exists() and not force:
        print(f"Bỏ qua {target.name}: đã có")
        return
    print("Đang tải bản trích xuất Việt Nam (khoảng 336 MB)...")
    download(config, settings["url"], target)
    record(folder, target.name, source=settings["url"], license="ODbL, © OpenStreetMap contributors")


def run(config, force=False):
    """Luôn tính lại cho mọi ga, vì file trích xuất đã có sẵn trong máy và danh sách ga có thể đổi."""
    settings = config["osm"]
    folder = path(settings["output"])
    if not (folder / settings["extract"]).exists() or force:
        fetch(config, force)
    result = extract(folder / settings["extract"], stations.load(config), settings)
    write_atomic(folder / settings["result"], json.dumps(result, ensure_ascii=False, indent=2))
    record(folder, settings["result"], source=settings["extract"], license="ODbL, © OpenStreetMap contributors")
    print(f"Đã tính đặc điểm vị trí cho {len(result)} ga")


def extract(file, all_stations, settings):
    try:
        import osmium
    except ImportError:
        raise CrawlError("Thiếu thư viện osmium: pip install -r requirements.txt") from None

    radius, roads = settings["radius_m"], set(settings["roads"])
    margin = radius / 111_000 * 1.5
    south, north = min(s["lat"] for s in all_stations) - margin, max(s["lat"] for s in all_stations) + margin
    west, east = min(s["lon"] for s in all_stations) - margin, max(s["lon"] for s in all_stations) + margin
    nodes = {}
    poi = {s["code"]: Counter() for s in all_stations}
    road_m = {s["code"]: Counter() for s in all_stations}

    def near(lat, lon):
        return [s["code"] for s in all_stations if meters(lat, lon, s["lat"], s["lon"]) <= radius]

    def categories(tags):
        return [name for name, rule in settings["poi"].items()
                if any(tags.get(key) and ("*" in values or tags.get(key) in values) for key, values in rule.items())]

    def count_poi(tags, lat, lon):
        matched = categories(tags)
        for code in near(lat, lon) if matched else []:
            poi[code].update(matched)

    class Handler(osmium.SimpleHandler):
        def node(self, node):
            lat, lon = node.location.lat, node.location.lon
            if south <= lat <= north and west <= lon <= east:
                nodes[node.id] = (lat, lon)
                if len(node.tags):
                    count_poi(node.tags, lat, lon)

        def way(self, way):
            shape = [nodes[n.ref] for n in way.nodes if n.ref in nodes]
            if not shape:
                return
            count_poi(way.tags, sum(p[0] for p in shape) / len(shape), sum(p[1] for p in shape) / len(shape))
            highway = way.tags.get("highway")
            if highway in roads:
                for a, b in zip(shape, shape[1:]):
                    for code in near((a[0] + b[0]) / 2, (a[1] + b[1]) / 2):
                        road_m[code][highway] += meters(*a, *b)

    Handler().apply_file(str(file))
    return {s["code"]: {"lat": s["lat"], "lon": s["lon"], "radius_m": radius,
                        "poi": {name: poi[s["code"]][name] for name in settings["poi"]},
                        "road_m": {name: round(road_m[s["code"]][name]) for name in settings["roads"]}}
            for s in all_stations}
