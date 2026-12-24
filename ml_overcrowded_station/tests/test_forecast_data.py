"""Test trên dữ liệu đã tải (D7a, F1, F2) và mô hình đã train. Máy chưa có dữ liệu thì bỏ qua."""
import unittest
from datetime import datetime, timedelta

import numpy as np
import pandas as pd

from crawl import stations
from crawl.common import load_yaml, meters, path
from eval import metrics
from src.forecast import dataset, run_daily, splits
from src.forecast.location import LocationIndex
from src.forecast.predict import VIETNAM, Forecaster
from src.forecast.traffic import new_baseline

TRAIN, CRAWL = load_yaml("train.yaml"), load_yaml("crawl.yaml")
HAS_DATA = path(TRAIN["m1_traffic"]["data"]).exists() and any(path(CRAWL["weather"]["output"]).glob("*.json"))
HAS_MODEL = HAS_DATA and (path(TRAIN["output"]["models"]) / "latest.txt").exists() and path(TRAIN["output"]["osm_points"]).exists()


@unittest.skipUnless(HAS_DATA, "chưa tải D7a/F2")
class ObservationTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.data = dataset.load_observations(TRAIN, CRAWL)

    def test_labels_weather_and_day_weight(self):
        self.assertEqual(self.data["label"].value_counts().sort_index().tolist(), [17978, 3839, 3707, 7917])
        self.assertFalse(self.data[["precipitation", "temperature_2m"]].isna().any(axis=None))
        first, _, _ = splits.t1_time(self.data, TRAIN)
        days = self.data.loc[first, "day"]
        heavy = (days == pd.Timestamp("2020-08-03")).to_numpy()
        self.assertLessEqual(dataset.day_weights(days, 1000)[heavy].sum(), 1000 + 1e-6)

    def test_t1_sizes_order_and_reference_baseline(self):
        a, b, c = splits.t1_time(self.data, TRAIN)
        self.assertEqual([a.sum(), b.sum(), c.sum()], [23435, 5716, 4290])
        day = self.data["day"]
        self.assertTrue(day[a].max() < day[b].min() <= day[b].max() < day[c].min())
        table = metrics.confusion(self.data.loc[c, "label"], new_baseline(TRAIN).fit(self.data[a]).predict(self.data[c]), 4)
        self.assertAlmostEqual(float(metrics.macro_f1(table)), 0.222, 2)
        self.assertAlmostEqual(metrics.congested(table)["recall"], 0.353, 2)

    def test_t2_never_shares_a_segment_between_train_and_test(self):
        sizes = {}
        for fold, a, b, c in splits.t2_area(self.data, TRAIN, CRAWL):
            segment = self.data["segment_id"]
            self.assertFalse(set(segment[a | b]) & set(segment[c]), fold)
            self.assertFalse(set(self.data["day"][a]) & set(self.data["day"][b]), fold)
            sizes[fold] = (int(c.sum()), int(a.sum() + b.sum()))
        self.assertEqual(sizes, {1: (12646, 17514), 2: (1024, 32016), 3: (597, 31632), 4: (1887, 30384),
                                 5: (2488, 29680), 6: (16191, 14273), 7: (7914, 23768)})


@unittest.skipUnless(HAS_MODEL, "chưa train hoặc chưa đọc OSM")
class ForecastTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.now = datetime(2026, 12, 28, tzinfo=VIETNAM)      # thứ Hai, không phải ngày lễ
        cls.forecaster = Forecaster(TRAIN, CRAWL, weather=None, now=cls.now)

    def at(self, lat, lon, *targets, forecaster=None, **options):
        return (forecaster or self.forecaster).forecast_at(lat, lon, list(targets), **options)

    def test_poi_count_matches_direct_count(self):
        points = pd.read_csv(path(TRAIN["output"]["osm_points"]))
        schools = points[points["kind"] == "school"]
        index = LocationIndex.load(TRAIN, CRAWL)
        for s in stations.load(CRAWL)[::13]:
            direct = sum(meters(s["lat"], s["lon"], lat, lon) <= 800 for lat, lon in zip(schools["lat"], schools["lon"]))
            self.assertEqual(index.features(s["lat"], s["lon"])["school_800m"][0], direct, s["code"])

    def test_result_contract(self):
        traffic, crowd = self.at(10.8497, 106.7717, self.now + timedelta(hours=17, minutes=44))
        self.assertEqual(traffic["targetAt"], "2026-12-28T17:30:00+07:00")
        self.assertEqual((traffic["kind"], crowd["kind"], traffic["type"]), ("TRAFFIC", "AREA_CROWD", "FORECAST"))
        self.assertAlmostEqual(sum(traffic["probabilities"].values()), 1, 3)
        self.assertTrue(0 <= crowd["congestedShare"] <= 1)
        self.assertLessEqual(len(traffic["roads"]), 3)
        self.assertNotIn("stationCode", traffic)

    def test_hours_without_data_have_no_level(self):
        for row in self.at(10.7725, 106.698, self.now + timedelta(hours=3), self.now + timedelta(hours=23)):
            self.assertEqual((row["basis"], row["level"], row["confidence"]), ("NO_TRAINING_DATA", None, None))

    def test_unapproved_model_is_not_used(self):
        trusted = Forecaster(TRAIN, CRAWL, now=self.now, approved=False)
        for row in self.at(10.7725, 106.698, self.now + timedelta(hours=8), forecaster=trusted):
            self.assertEqual((row["basis"], row["confidence"]), ("BASELINE", "LOW"))

    def test_model_path_with_and_without_weather(self):
        approved = Forecaster(TRAIN, CRAWL, now=self.now, approved=True)
        when = self.now + timedelta(hours=8)
        self.assertEqual(self.at(10.7725, 106.698, when, forecaster=approved)[0]["basis"], "MODEL_PARTIAL")
        hours = pd.date_range("2026-12-28", periods=48, freq="h")
        approved.weather = pd.concat([pd.DataFrame({"weather_point": p, "hour": hours, "precipitation": 0.0, "temperature_2m": 28.0})
                                      for p in range(3)]).set_index(["weather_point", "hour"])
        row = self.at(10.7725, 106.698, when, forecaster=approved, coordinate_source="wikidata")[0]
        self.assertEqual((row["basis"], row["confidence"]), ("MODEL", "MEDIUM"))
        self.assertEqual(self.at(10.7725, 106.698, when, forecaster=approved, coordinate_source="nominatim")[0]["confidence"], "LOW")

    def test_station_without_any_road_still_gets_a_forecast(self):
        station = next(s for s in stations.load(CRAWL) if s["code"] == "L4-13")
        for row in self.at(station["lat"], station["lon"], self.now + timedelta(hours=8)):
            self.assertEqual((row["basis"], row["roads"]), ("BASELINE", []))
            self.assertIsNotNone(row["level"])

    def test_invalid_input(self):
        with self.assertRaises(ValueError):
            self.at(21.0, 105.8, self.now + timedelta(hours=8))
        with self.assertRaises(ValueError):
            self.at(10.7725, 106.698, datetime(2026, 12, 28, 8))
        for wrong in (timedelta(days=8), timedelta(days=-1)):
            with self.assertRaises(ValueError):
                self.at(10.7725, 106.698, self.now + wrong)

    def test_daily_run_matches_single_forecast_and_survives_a_bad_station(self):
        good = next(s for s in stations.load(CRAWL) if s["code"] == "ST011")
        rows, failed = run_daily.run(self.now.date(), forecaster=self.forecaster,
                                     station_list=[good, {"code": "BAD", "lat": 0.0, "lon": 0.0}])
        self.assertEqual([f["stationCode"] for f in failed], ["BAD"])
        self.assertEqual(len(rows), 34 * 7 * 2)
        when = datetime.fromisoformat(rows[40]["targetAt"])
        single = self.at(good["lat"], good["lon"], when, coordinate_source=good["coord_source"])
        self.assertEqual({k: v for k, v in rows[40].items() if k != "stationCode"}, single[0])


if __name__ == "__main__":
    unittest.main()
