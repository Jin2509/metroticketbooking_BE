"""D7a: đọc quan sát kẹt xe, đổi giờ UTC sang giờ Việt Nam, gán nhãn, trọng số ngày và ghép thời tiết (F2)."""
import hashlib
import json

import numpy as np
import pandas as pd

from crawl.common import CrawlError, load_yaml, path

SLOT_MINUTES = 30
TIMEZONE = "Asia/Ho_Chi_Minh"


def vietnam_time(dates, periods, offset_hours):
    """`date` + `period_H_MM` là giờ UTC. Trả về giờ Việt Nam (không gắn múi giờ, để tính khung và thứ)."""
    parts = periods.str.extract(r"^period_(\d{1,2})_(\d{2})$").astype(int)
    return (pd.to_datetime(dates) + pd.to_timedelta(parts[0], unit="h") + pd.to_timedelta(parts[1], unit="m")
            + pd.Timedelta(hours=offset_hours))


def add_time(frame, column="time"):
    """Cột thời gian suy từ giờ Việt Nam."""
    time = frame[column].dt
    slot = time.hour * 2 + time.minute // SLOT_MINUTES
    frame["slot"] = slot
    frame["day"] = time.normalize()
    frame["is_weekend"] = (time.day_of_week >= 5).astype(int)
    frame["slot_sin"], frame["slot_cos"] = np.sin(2 * np.pi * slot / 48), np.cos(2 * np.pi * slot / 48)
    weekday = time.day_of_week
    frame["weekday_sin"], frame["weekday_cos"] = np.sin(2 * np.pi * weekday / 7), np.cos(2 * np.pi * weekday / 7)
    return frame


def street_type(values, known):
    """Gộp `*_link` về loại gốc; giá trị rác (house, bank...) thành `other`."""
    base = values.fillna("").str.replace("_link", "", regex=False)
    return base.where(base.isin(known), "other")


def haversine(lat1, lon1, lat2, lon2):
    """Khoảng cách mét, nhận mảng numpy; cùng công thức và bán kính với `crawl.common.meters`."""
    p1, p2 = np.radians(lat1), np.radians(lat2)
    a = np.sin((p2 - p1) / 2) ** 2 + np.cos(p1) * np.cos(p2) * np.sin(np.radians(np.subtract(lon2, lon1)) / 2) ** 2
    return 2 * 6371000 * np.arcsin(np.sqrt(a))


def load_segments(train):
    """Mọi đoạn đường trong segments.csv, kể cả đoạn chưa từng được quan sát. Vị trí là trung điểm đoạn."""
    settings = train["m1_traffic"]
    segments = pd.read_csv(existing(settings["segments"]), encoding="utf-8-sig",
                           usecols=["_id", "s_node_id", "e_node_id", "length", "street_level", "street_name", "street_type"])
    nodes = pd.read_csv(existing(settings["nodes"]), encoding="utf-8-sig").set_index("_id")
    start, end = nodes.reindex(segments["s_node_id"]), nodes.reindex(segments["e_node_id"])
    segments["lat"] = (start["lat"].to_numpy() + end["lat"].to_numpy()) / 2
    segments["lon"] = (start["long"].to_numpy() + end["long"].to_numpy()) / 2
    segments["street_type"] = street_type(segments["street_type"], settings["street_types"])
    return segments.rename(columns={"_id": "segment_id"}).drop(columns=["s_node_id", "e_node_id"]).dropna(
        subset=["lat", "lon"]).reset_index(drop=True)


def load_weather(crawl):
    """Thời tiết lịch sử theo giờ Việt Nam: chỉ số (điểm, giờ)."""
    frames = []
    folder = path(crawl["weather"]["output"])
    for index, point in enumerate(crawl["weather"]["points"]):
        files = sorted(folder.glob(f"{point['name']}_*.json"))
        if not files:
            raise CrawlError(f"Chưa có thời tiết của {point['name']}: chạy `python -m crawl weather`")
        for file in files:
            frames.append(hourly_frame(json.loads(file.read_text(encoding="utf-8")), index))
    return pd.concat(frames).drop_duplicates(["weather_point", "hour"]).set_index(["weather_point", "hour"])


def hourly_frame(payload, index):
    hourly = payload["hourly"]
    return pd.DataFrame({"weather_point": index, "hour": pd.to_datetime(hourly["time"]),
                         "precipitation": hourly["precipitation"], "temperature_2m": hourly["temperature_2m"]})


def nearest_weather_point(lat, lon, crawl):
    points = crawl["weather"]["points"]
    return np.argmin([haversine(lat, lon, p["lat"], p["lon"]) for p in points], axis=0)


def add_weather(frame, weather, crawl, column="time"):
    keys = pd.MultiIndex.from_arrays([nearest_weather_point(frame["lat"], frame["lon"], crawl),
                                      frame[column].dt.floor("h")])
    values = weather.reindex(keys)
    for name in ("precipitation", "temperature_2m"):
        frame[name] = values[name].to_numpy()
    return frame


def load_observations(train=None, crawl=None):
    """Mỗi dòng: một đoạn đường trong một khung 30 phút, có nhãn 0–3 và các cột thời gian, đường, thời tiết."""
    train, crawl = train or load_yaml("train.yaml"), crawl or load_yaml("crawl.yaml")
    settings = train["m1_traffic"]
    raw = pd.read_csv(existing(settings["data"]), encoding="utf-8-sig")
    order = train["levels"]["order"]
    frame = pd.DataFrame({
        "segment_id": raw["segment_id"],
        "time": vietnam_time(raw["date"], raw["period"], settings["source_utc_offset_hours"]),
        "label": raw["LOS"].map({los: order.index(level) for los, level in train["levels"]["from_los"].items()}),
        "lat": (raw["lat_snode"] + raw["lat_enode"]) / 2, "lon": (raw["long_snode"] + raw["long_enode"]) / 2,
        "length": raw["length"], "street_level": raw["street_level"],
        "street_type": street_type(raw["street_type"], settings["street_types"]),
    })
    if frame["label"].isna().any():
        raise CrawlError("train.csv có LOS ngoài bảng quy đổi levels.from_los")
    add_time(frame)
    return add_weather(frame, load_weather(crawl), crawl)


def day_weights(days, cap):
    """Không để một ngày thu dữ liệu dồn dập chi phối mô hình: tổng trọng số mỗi ngày tối đa `cap`."""
    return np.minimum(1.0, cap / days.map(days.value_counts()).to_numpy())


def data_fingerprint(files):
    digest = hashlib.sha256()
    for file in files:
        digest.update(existing(file).read_bytes())
    return digest.hexdigest()


def existing(relative):
    file = path(relative)
    if not file.exists():
        raise CrawlError(f"Chưa có {relative}: chạy `python -m crawl kaggle`")
    return file
