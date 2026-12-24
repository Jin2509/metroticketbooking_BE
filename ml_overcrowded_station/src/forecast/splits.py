"""Chia tập: T1 theo thời gian, T2 theo khu vực. Không có cách chia ngẫu nhiên theo dòng."""
import numpy as np
import pandas as pd

from crawl import stations
from crawl.common import CrawlError, load_yaml

from .dataset import haversine


def t1_time(observations, train):
    """Trả về ba mặt nạ boolean: train, validation, test."""
    settings = train["splits"]["t1_time"]
    first, second = pd.Timestamp(settings["train_until"]), pd.Timestamp(settings["validation_until"])
    day = observations["day"]
    return (day <= first).to_numpy(), ((day > first) & (day <= second)).to_numpy(), (day > second).to_numpy()


def fold_stations(crawl):
    by_code = {s["code"]: s for s in stations.load(crawl)}
    folds = {int(k): v for k, v in load_yaml("folds.yaml")["folds"].items()}
    unknown = sorted({code for codes in folds.values() for code in codes} - set(by_code))
    if unknown:
        raise CrawlError(f"folds.yaml có ga không tồn tại: {', '.join(unknown)}")
    return {fold: [by_code[code] for code in codes] for fold, codes in folds.items()}


def nearest_station_m(lat, lon, group):
    lat, lon = np.asarray(lat), np.asarray(lon)
    return np.min([haversine(lat, lon, s["lat"], s["lon"]) for s in group], axis=0)


def t2_area(observations, train, crawl):
    """Sinh (fold, train, validation, test). Đoạn trong vùng đệm 2.000–2.500 m quanh ga của fold bị bỏ."""
    settings = train["splits"]["t2_area"]
    for fold, group in fold_stations(crawl).items():
        distance = nearest_station_m(observations["lat"], observations["lon"], group)
        test = distance <= settings["radius_m"]
        outside = distance > settings["radius_m"] + settings["buffer_m"]
        days = np.sort(observations.loc[outside, "day"].unique())
        count = max(1, round(len(days) * settings["validation_day_share"]))
        chosen = np.random.default_rng(train["seed"]).choice(days, count, replace=False)
        validation = outside & observations["day"].isin(chosen).to_numpy()
        yield fold, outside & ~validation, validation, test
