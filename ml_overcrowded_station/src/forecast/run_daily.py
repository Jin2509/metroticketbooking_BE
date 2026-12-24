"""Dự báo 7 ngày cho mọi ga quy hoạch, ghi ra file (chạy thử, không ghi DB):

    python -m src.forecast.run_daily [--date YYYY-MM-DD] [--no-weather]
"""
import argparse
import json
import sys
import time
from datetime import datetime, timedelta

import numpy as np

from crawl import stations
from crawl.common import CrawlError, load_yaml, path, write_atomic

from .predict import VIETNAM, Forecaster, fetch_weather


def targets(first_day, train):
    start = datetime(first_day.year, first_day.month, first_day.day, tzinfo=VIETNAM)
    return [start + timedelta(days=d, minutes=30 * slot) for d in range(train["horizon_days"])
            for slot in range(train["slots"]["first"], train["slots"]["last"] + 1)]


def run(first_day, *, forecaster, station_list):
    """Trả (các dòng dự báo, danh sách ga lỗi). Một ga lỗi không làm hỏng các ga khác."""
    plans, failed = {}, []
    for s in station_list:
        try:
            plans[s["code"]] = (s, forecaster.plan(s["lat"], s["lon"]))
        except Exception as error:                      # ga lỗi được ghi lại trong run.json, các ga khác vẫn chạy
            failed.append({"stationCode": s["code"], "error": f"{type(error).__name__}: {error}"})
    # Vòng 2 km của các ga chồng nhau: dự báo mỗi đoạn đúng một lần cho mỗi khung giờ rồi chia lại cho từng ga.
    union = np.unique(np.concatenate([plan.index for _, plan in plans.values()] + [np.array([], int)])).astype(int)
    rows = {code: [] for code in plans}
    for target in targets(first_day, forecaster.train):
        probabilities, complete = forecaster.segment_probabilities(union, target) if len(union) else (None, True)
        for code, (s, plan) in plans.items():
            part = None if plan.empty else probabilities[np.searchsorted(union, plan.index)]
            rows[code] += [{"stationCode": code, **row}
                           for row in forecaster.rows(plan, target, part, complete, s.get("coord_source"))]
    return [row for code in rows for row in rows[code]], failed


def main():
    parser = argparse.ArgumentParser(prog="python -m src.forecast.run_daily")
    parser.add_argument("--date", type=lambda text: datetime.strptime(text, "%Y-%m-%d").date(), help="ngày đầu tiên, mặc định hôm nay")
    parser.add_argument("--no-weather", action="store_true", help="không gọi Open-Meteo, dự báo với thời tiết thiếu")
    args = parser.parse_args()
    began = time.monotonic()
    train, crawl = load_yaml("train.yaml"), load_yaml("crawl.yaml")
    day = args.date or datetime.now(VIETNAM).date()
    folder = path(train["output"]["forecasts"]) / day.isoformat()
    summary = {"date": day.isoformat(), "started_at": datetime.now(VIETNAM).isoformat(timespec="seconds"), "status": "FAILED"}
    try:
        weather = None if args.no_weather else fetch_weather(crawl)
        forecaster = Forecaster(train, crawl, weather=weather, now=datetime(day.year, day.month, day.day, tzinfo=VIETNAM))
        station_list = stations.load(crawl)
        rows, failed = run(day, forecaster=forecaster, station_list=station_list)
        write_atomic(folder / "forecast.jsonl", "".join(json.dumps(r, ensure_ascii=False) + "\n" for r in rows))
        expected = train["horizon_days"] * (train["slots"]["last"] - train["slots"]["first"] + 1) * 2
        counts = {}
        for row in rows:
            if row["level"] is not None:
                counts[row["stationCode"]] = counts.get(row["stationCode"], 0) + 1
        ok = sum(1 for n in counts.values() if n == expected)
        summary.update(status="SUCCEEDED" if ok == len(station_list) else "PARTIAL" if ok else "FAILED",
                       model_version=forecaster.model.meta.get("version"), m1_approved=forecaster.approved,
                       weather=weather is not None, rows=len(rows), stations_ok=ok, stations_total=len(station_list),
                       stations_failed=failed)
    except CrawlError as error:
        summary["error"] = str(error)
    summary["seconds"] = round(time.monotonic() - began, 1)
    write_atomic(folder / "run.json", json.dumps(summary, ensure_ascii=False, indent=1) + "\n")
    print(json.dumps(summary, ensure_ascii=False))
    sys.exit(1 if summary["status"] == "FAILED" else 0)


if __name__ == "__main__":
    main()
