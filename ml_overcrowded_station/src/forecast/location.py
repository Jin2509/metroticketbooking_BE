"""Đặc trưng vị trí cho tọa độ bất kỳ, tính từ bản trích xuất OpenStreetMap. Không cần mã hay tên ga."""
import json
import sys

import numpy as np
import pandas as pd
from sklearn.neighbors import BallTree

from crawl.common import CrawlError, load_yaml, meters, path

from .dataset import haversine

EARTH_M = 6371000
INNER_M, OUTER_M = 800, 2000
ROADS = ("primary", "secondary", "tertiary")


def categories(tags, rules):
    """Cùng quy tắc `osm.poi` của crawler (crawl/osm.py)."""
    return [name for name, rule in rules.items()
            if any(tags.get(key) and ("*" in values or tags.get(key) in values) for key, values in rule.items())]


def read_osm(crawl):
    """Đọc file OSM một lần: điểm tiện ích và các khúc đường (trung điểm + chiều dài) trong vùng TP.HCM."""
    import osmium

    settings, box = crawl["osm"], crawl["coords"]["bbox"]
    file = path(settings["output"]) / settings["extract"]
    if not file.exists():
        raise CrawlError("Chưa có file OSM: chạy `python -m crawl osm`")
    margin = 0.03                                         # đủ cho vòng 2 km quanh điểm nằm ở rìa
    south, north = box["south"] - margin, box["north"] + margin
    west, east = box["west"] - margin, box["east"] + margin
    keys = sorted({key for rule in settings["poi"].values() for key in rule} | {"highway"})
    rows = []
    objects = osmium.FileProcessor(str(file), osmium.osm.NODE | osmium.osm.WAY).with_locations().with_filter(
        osmium.filter.KeyFilter(*keys))
    for item in objects:
        if item.is_node():
            shape = [(item.location.lat, item.location.lon)]
        else:
            shape = [(n.location.lat, n.location.lon) for n in item.nodes if n.location.valid()]
        shape = [p for p in shape if south <= p[0] <= north and west <= p[1] <= east]
        if not shape:
            continue
        lat, lon = sum(p[0] for p in shape) / len(shape), sum(p[1] for p in shape) / len(shape)
        rows += [(name, lat, lon, 0.0) for name in categories(item.tags, settings["poi"])]
        if item.is_way() and item.tags.get("highway") in ROADS:
            rows += [(f"road_{item.tags.get('highway')}", (a[0] + b[0]) / 2, (a[1] + b[1]) / 2, meters(*a, *b))
                     for a, b in zip(shape, shape[1:])]
    return pd.DataFrame(rows, columns=["kind", "lat", "lon", "length_m"])


def osm_points(train=None, crawl=None):
    """Điểm OSM đã trích; đọc lại khi file OSM hoặc quy tắc phân loại đổi."""
    train, crawl = train or load_yaml("train.yaml"), crawl or load_yaml("crawl.yaml")
    target = path(train["output"]["osm_points"])
    extract = path(crawl["osm"]["output"]) / crawl["osm"]["extract"]
    key = json.dumps([crawl["osm"]["poi"], extract.stat().st_size if extract.exists() else None], sort_keys=True)
    marker = target.with_name(target.name + ".key")
    if target.exists() and (not extract.exists() or (marker.exists() and marker.read_text() == key)):
        return pd.read_csv(target)
    print("Đang đọc file OSM (chỉ lần đầu)...", file=sys.stderr)
    points = read_osm(crawl)
    target.parent.mkdir(parents=True, exist_ok=True)
    points.to_csv(target, index=False, float_format="%.7f")
    marker.write_text(key)
    return pd.read_csv(target)


class LocationIndex:
    """Đếm tiện ích và chiều dài đường quanh tọa độ. 0–800 m và 800 m–2 km là hai vòng rời nhau."""

    def __init__(self, points, train, poi):
        self.center = train["m1_traffic"]["center"]
        self.poi = list(poi)
        self.trees, self.lengths = {}, {}
        for kind, group in points.groupby("kind"):
            self.trees[kind] = BallTree(np.radians(group[["lat", "lon"]].to_numpy()), metric="haversine")
            self.lengths[kind] = group["length_m"].to_numpy()

    @classmethod
    def load(cls, train=None, crawl=None):
        train, crawl = train or load_yaml("train.yaml"), crawl or load_yaml("crawl.yaml")
        return cls(osm_points(train, crawl), train, crawl["osm"]["poi"])

    def features(self, lat, lon):
        lat, lon = np.atleast_1d(np.asarray(lat, float)), np.atleast_1d(np.asarray(lon, float))
        where = np.radians(np.column_stack([lat, lon]))
        result = {"distance_to_center_m": haversine(lat, lon, self.center["lat"], self.center["lon"])}
        for kind in self.poi:
            inner, outer = self.count(kind, where, INNER_M), self.count(kind, where, OUTER_M)
            result[f"{kind}_800m"], result[f"{kind}_2km"] = inner, outer - inner
        for road in ROADS:
            result[f"road_km_{road}_2km"] = self.road_km(f"road_{road}", where)
        return pd.DataFrame(result)

    def count(self, kind, where, radius):
        if kind not in self.trees:
            return np.zeros(len(where), int)
        return self.trees[kind].query_radius(where, radius / EARTH_M, count_only=True)

    def road_km(self, kind, where, chunk=4000):
        total = np.zeros(len(where))
        if kind not in self.trees:
            return total
        for start in range(0, len(where), chunk):
            found = self.trees[kind].query_radius(where[start:start + chunk], OUTER_M / EARTH_M)
            total[start:start + chunk] = [self.lengths[kind][index].sum() for index in found]
        return total / 1000
