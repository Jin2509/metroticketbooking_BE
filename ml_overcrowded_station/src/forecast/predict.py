"""Dự báo cho một tọa độ và nhiều thời điểm. Không nhận mã hay tên ga: ga chỉ là một tọa độ."""
import json
import sys
from datetime import date, datetime, timedelta
from zoneinfo import ZoneInfo

import numpy as np
import pandas as pd

from crawl.common import CrawlError, get, load_yaml, path

from . import area, confidence, dataset
from .baseline import median_level
from .location import LocationIndex
from .traffic import TrafficModel, decide

VIETNAM = ZoneInfo(dataset.TIMEZONE)


def fetch_weather(crawl):
    """Dự báo thời tiết 7 ngày ở ba điểm F2. Lỗi mạng thì trả None: vẫn dự báo, chỉ hạ tin cậy."""
    settings, frames = crawl["weather"], []
    try:
        for index, point in enumerate(settings["points"]):
            payload = get(crawl, settings["forecast_url"], {
                "latitude": point["lat"], "longitude": point["lon"], "hourly": "precipitation,temperature_2m",
                "forecast_days": 8, "timezone": crawl["timezone"]}, max_attempts=2).json()
            frames.append(dataset.hourly_frame(payload, index))
    except (CrawlError, KeyError, ValueError) as error:
        print(f"Không lấy được dự báo thời tiết: {error}", file=sys.stderr)
        return None
    return pd.concat(frames).set_index(["weather_point", "hour"])


def latest_model(train):
    """Mô hình mới nhất, hoặc None nếu chưa train."""
    marker = path(train["output"]["models"]) / "latest.txt"
    if not marker.exists():
        return None
    folder = marker.parent / marker.read_text(encoding="utf-8").strip()
    return TrafficModel.load(folder) if (folder / "model.json").exists() else None


def segment_locations(segments, train, crawl):
    """Đặc trưng vị trí của mọi đoạn đường, lưu đệm vì chỉ đổi khi dữ liệu đường hoặc OSM đổi."""
    target = path("data/interim/segment_location.csv.gz")
    marker = target.with_name(target.name + ".key")
    points = path(train["output"]["osm_points"])
    index = LocationIndex.load(train, crawl)
    key = json.dumps([dataset.data_fingerprint([train["m1_traffic"]["segments"], str(points)]), len(segments)])
    if target.exists() and marker.exists() and marker.read_text() == key:
        return pd.read_csv(target)
    located = index.features(segments["lat"], segments["lon"])
    located.to_csv(target, index=False, float_format="%.9g")
    marker.write_text(key)
    return located


class Forecaster:
    """Nạp mô hình và dữ liệu đường một lần, dự báo cho nhiều tọa độ."""

    def __init__(self, train=None, crawl=None, weather=None, now=None, model="latest", approved=None):
        self.train, self.crawl = train or load_yaml("train.yaml"), crawl or load_yaml("crawl.yaml")
        self.model = latest_model(self.train) if model == "latest" else model
        if self.model is None:
            raise CrawlError("Chưa có mô hình: chạy `python -m train.train_traffic`")
        # Mô hình không đạt tiêu chí thì chỉ dùng mốc trung vị (basis = BASELINE).
        self.approved = self.model.meta.get("conclusion", {}).get("m1") == "M1_PASS" if approved is None else approved
        self.weather = weather
        self.now = now or datetime.now(VIETNAM)
        self.generated_at = datetime.now(VIETNAM).isoformat(timespec="seconds")
        segments = dataset.load_segments(self.train)
        try:
            located, self.has_osm = segment_locations(segments, self.train, self.crawl), True
        except CrawlError as error:
            print(f"Thiếu đặc trưng OSM: {error}", file=sys.stderr)
            columns = [c for c in self.train["m1_traffic"]["features"]["location"]]
            located, self.has_osm = pd.DataFrame(np.nan, index=segments.index, columns=columns), False
        self.segments = pd.concat([segments, located], axis=1)
        self.observed = self.segments["segment_id"].isin(
            pd.read_csv(dataset.existing(self.train["m1_traffic"]["data"]), usecols=["segment_id"])["segment_id"]).to_numpy()
        self.holidays = [(h["start"], h["end"]) for h in load_yaml("holidays.yaml")["holidays"]]

    def is_holiday(self, day: date):
        return any(start <= day <= end for start, end in self.holidays)

    def plan(self, lat, lon):
        box = self.crawl["coords"]["bbox"]
        if not (box["south"] <= lat <= box["north"] and box["west"] <= lon <= box["east"]):
            raise ValueError(f"Tọa độ ({lat}, {lon}) nằm ngoài vùng TP.HCM")
        return area.AreaPlan(self.segments, lat, lon, self.train["aggregation"])

    def slot_of(self, target):
        if target.tzinfo is None:
            raise ValueError("Thời điểm dự báo phải có múi giờ")
        local = target.astimezone(VIETNAM)
        local = local.replace(minute=local.minute // 30 * 30, second=0, microsecond=0)
        if not self.now.date() <= local.date() or local > self.now + timedelta(days=self.train["horizon_days"]):
            raise ValueError(f"Chỉ dự báo từ hôm nay đến {self.train['horizon_days']} ngày tới")
        return local

    def in_range(self, local):
        slots = self.train["slots"]
        return slots["first"] <= local.hour * 2 + local.minute // 30 <= slots["last"]

    def segment_probabilities(self, index, local):
        """Xác suất 4 mức của các đoạn đường tại một khung giờ. Trả thêm cờ đủ đầu vào (thời tiết, OSM)."""
        frame = self.segments.iloc[index].assign(time=pd.Timestamp(local.replace(tzinfo=None)))
        dataset.add_time(frame)
        if not self.approved:
            return self.model.baseline.predict_proba(frame), False
        if self.weather is None:
            frame["precipitation"] = frame["temperature_2m"] = np.nan
        else:
            dataset.add_weather(frame, self.weather, self.crawl)
        complete = self.has_osm and not frame[["precipitation", "temperature_2m"]].isna().any(axis=None)
        return self.model.predict_proba(frame, self.train), complete

    def empty_area(self, local):
        """Vùng không có đoạn đường nào trong dữ liệu (L4-13): mốc trung vị với cấp đường 4."""
        frame = dataset.add_time(pd.DataFrame({"time": [pd.Timestamp(local.replace(tzinfo=None))], "street_level": [4]}))
        return self.model.baseline.predict_proba(frame)

    def rows(self, plan, local, probabilities, complete, coordinate_source=None):
        """Hai dòng kết quả (TRAFFIC, AREA_CROWD) cho một vùng và một khung giờ."""
        slot = local.hour * 2 + local.minute // 30
        basis = confidence.basis_of(slot, self.train["slots"], model_ready=self.approved,
                                    segment_count=0 if plan.empty else len(plan.index), inputs_complete=complete)
        trust = confidence.confidence_of(basis, self.train["confidence"],
                                         observed_segments=int(self.observed[plan.index].sum()),
                                         coordinate_source=coordinate_source, holiday=self.is_holiday(local.date()))
        common = {"type": "FORECAST", "radiusM": self.train["aggregation"]["radius_m"], "targetAt": local.isoformat(),
                  "confidence": trust, "basis": basis, "modelVersion": self.model.meta.get("version"),
                  "generatedAt": self.generated_at}
        if basis == "NO_TRAINING_DATA":
            return [{"kind": "TRAFFIC", **common, "level": None, "probabilities": None, "roads": []},
                    {"kind": "AREA_CROWD", **common, "level": None, "congestedShare": None, "roads": []}]
        if plan.empty:
            chance, roads = self.empty_area(local)[0], []
            share = float(chance[2:].sum())
        else:
            (chance, roads), share = plan.traffic(probabilities), plan.share(probabilities)
        level = median_level(chance[None, :])[0] if basis == "BASELINE" else decide(chance[None, :], self.model.tau)[0]
        order = self.train["levels"]["order"]
        return [{"kind": "TRAFFIC", **common, "level": order[int(level)],
                 "probabilities": {name: round(float(p), 4) for name, p in zip(order, chance)}, "roads": roads},
                {"kind": "AREA_CROWD", **common, "level": area.area_level(share, self.train["m2_area"]),
                 "congestedShare": round(share, 4), "roads": []}]

    def forecast_at(self, lat, lon, targets, *, coordinate_source=None):
        plan, result = self.plan(lat, lon), []
        for target in targets:
            local = self.slot_of(target)
            probabilities, complete = None, True
            if self.in_range(local) and not plan.empty:
                probabilities, complete = self.segment_probabilities(plan.index, local)
            result += self.rows(plan, local, probabilities, complete, coordinate_source)
        return result


_default = None


def forecast_at(lat: float, lon: float, targets: list[datetime], *, coordinate_source: str | None = None) -> list[dict]:
    """Dự báo TRAFFIC và AREA_CROWD trong 2 km quanh tọa độ, cho từng thời điểm (phải có múi giờ, tối đa 7 ngày tới)."""
    global _default
    if _default is None or _default.now.date() != datetime.now(VIETNAM).date():
        crawl = load_yaml("crawl.yaml")
        _default = Forecaster(crawl=crawl, weather=fetch_weather(crawl))
    _default.now = datetime.now(VIETNAM)
    return _default.forecast_at(lat, lon, targets, coordinate_source=coordinate_source)
