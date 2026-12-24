"""Test tính tay cho các hàm thuần của mô hình dự báo, không cần dữ liệu đã tải."""
import unittest
from datetime import date

import numpy as np
import pandas as pd

from crawl.common import load_yaml, meters
from eval import metrics
from src.forecast import area, confidence, dataset, features, traffic
from src.forecast.baseline import MedianBaseline, median_level
from src.forecast.location import LocationIndex

TRAIN = load_yaml("train.yaml")


class DatasetTest(unittest.TestCase):
    def test_period_is_utc_and_becomes_vietnam_time(self):
        time = dataset.vietnam_time(pd.Series(["2020-08-02"]), pd.Series(["period_23_30"]), 7)
        self.assertEqual(str(time[0]), "2020-08-03 06:30:00")
        frame = dataset.add_time(pd.DataFrame({"time": time}))
        self.assertEqual((frame["slot"][0], frame["is_weekend"][0], str(frame["day"][0].date())), (13, 0, "2020-08-03"))

    def test_link_roads_join_their_class_and_garbage_becomes_other(self):
        known = TRAIN["m1_traffic"]["street_types"]
        self.assertEqual(dataset.street_type(pd.Series(["primary_link", "bank", None, "trunk"]), known).tolist(),
                         ["primary", "other", "other", "trunk"])

    def test_one_day_cannot_dominate(self):
        weights = dataset.day_weights(pd.Series(["a"] * 4000 + ["b"] * 10), 1000)
        self.assertAlmostEqual(weights[:4000].sum(), 1000)
        self.assertEqual(weights[4000:].tolist(), [1.0] * 10)

    def test_distance_matches_crawler(self):
        self.assertAlmostEqual(float(dataset.haversine(10.77, 106.69, 10.80, 106.72)), meters(10.77, 106.69, 10.80, 106.72), 6)


class FeatureTest(unittest.TestCase):
    def frame(self):
        frame = pd.DataFrame({name: [1.0] for name in features.names(TRAIN)})
        frame["street_type"] = "other"
        return frame

    def test_identifier_and_coordinates_are_rejected(self):
        for name in ("station_id", "segment_id", "street_name", "lat", "lon", "is_tet", "max_velocity"):
            with self.assertRaises(features.ForbiddenFeature):
                features.check_columns([name], TRAIN)

    def test_forbidden_column_declared_in_config_is_rejected(self):
        bad = load_yaml("train.yaml")
        bad["m1_traffic"]["features"]["road"].append("street_id")
        with self.assertRaises(features.ForbiddenFeature):
            features.matrix(self.frame().assign(street_id=1), bad)

    def test_unknown_or_missing_column_is_rejected(self):
        with self.assertRaises(features.ForbiddenFeature):
            features.check_columns(["mystery"], TRAIN)
        with self.assertRaises(features.ForbiddenFeature):
            features.matrix(self.frame().drop(columns="length"), TRAIN)

    def test_extra_columns_never_reach_the_model(self):
        data = features.matrix(self.frame().assign(segment_id=5), TRAIN)
        self.assertEqual(list(data.columns), features.names(TRAIN))


class ModelRuleTest(unittest.TestCase):
    def test_decision_rule(self):
        chance = np.array([[0.5, 0.2, 0.1, 0.2], [0.4, 0.35, 0.05, 0.2], [0.1, 0.6, 0.2, 0.1]])
        self.assertEqual(traffic.decide(chance, 0.30).tolist(), [3, 0, 2])
        self.assertEqual(traffic.decide(chance, 0.60).tolist(), [0, 0, 1])

    def test_temperature_one_changes_nothing_and_high_temperature_flattens(self):
        chance = np.array([[0.7, 0.1, 0.1, 0.1]])
        np.testing.assert_allclose(traffic.temperature_scale(chance, 1.0), chance)
        self.assertLess(traffic.temperature_scale(chance, 3.0)[0, 0], 0.7)

    def test_median_takes_lower_level_on_ties(self):
        self.assertEqual(median_level(np.array([[5, 0, 0, 5], [1, 1, 1, 0], [0, 0, 0, 9]])).tolist(), [0, 1, 3])

    def test_baseline_falls_back_when_group_is_small(self):
        rows = [(20, 0, 1, 3)] * 12 + [(20, 0, 2, 0)] * 3 + [(30, 0, 1, 0)] * 20
        frame = pd.DataFrame(rows, columns=["slot", "is_weekend", "street_level", "label"])
        base = MedianBaseline(["slot", "is_weekend", "street_level"], min_rows=10).fit(frame)
        asked = pd.DataFrame([(20, 0, 1), (20, 0, 2), (40, 1, 1)], columns=["slot", "is_weekend", "street_level"])
        self.assertEqual(base.predict(asked).tolist(), [3, 3, 0])        # nhóm đủ dòng, lùi về khung, lùi về toàn bộ
        np.testing.assert_allclose(base.predict_proba(asked)[0], [1 / 16, 1 / 16, 1 / 16, 13 / 16])
        again = MedianBaseline.from_dict(base.to_dict())
        np.testing.assert_allclose(again.predict_proba(asked), base.predict_proba(asked))


class MetricTest(unittest.TestCase):
    def test_macro_f1_and_recall(self):
        table = metrics.confusion([0, 0, 2, 3], [0, 1, 3, 0], 4)
        self.assertAlmostEqual(float(metrics.macro_f1(table)), 0.5 / 4)
        self.assertEqual(metrics.congested(table), {"recall": 0.5, "precision": 1.0})

    def test_ece(self):
        chance = np.array([[0.8, 0.2, 0, 0]] * 10)
        self.assertAlmostEqual(metrics.ece(chance, [0] * 8 + [1] * 2, [0] * 10), 0.0)
        self.assertAlmostEqual(metrics.ece(chance, [0] * 5 + [1] * 5, [0] * 10), 0.3)

    def test_bootstrap_resamples_days_and_sees_a_clear_gap(self):
        days = np.repeat(np.arange(20), 4)
        truth = np.tile([0, 1, 2, 3], 20)
        result = metrics.paired_bootstrap([(days, truth, truth, np.zeros(80, int), 4)], rounds=200)
        self.assertAlmostEqual(result["difference"], 1 - 0.4 / 4)
        self.assertGreater(result["low"], 0)
        same = metrics.paired_bootstrap([(days, truth, truth, truth, 4)], rounds=50)
        self.assertEqual((same["low"], same["high"]), (0, 0))


class AreaTest(unittest.TestCase):
    """Ví dụ 3 đoạn tính tay: hai đoạn trục A gần ga, một đoạn đường nhỏ B ở vòng ngoài."""

    def setUp(self):
        self.settings = TRAIN["aggregation"]
        step = 1 / 111_195                                    # khoảng 1 m theo vĩ độ
        self.segments = pd.DataFrame({
            "lat": [10.8, 10.8 + 1000 * step, 10.8 + 1500 * step, 10.9], "lon": [106.7] * 4,
            "length": [400.0, 200.0, 100.0, 50.0], "street_level": [1, 1, 4, 1], "street_name": ["A", "A", "B", "Xa"]})
        self.chance = np.array([[0.2, 0.2, 0.4, 0.2], [0.8, 0.2, 0.0, 0.0], [0.0, 0.0, 0.0, 1.0]])

    def test_hand_computed_example(self):
        plan = area.AreaPlan(self.segments, 10.8, 106.7, self.settings)
        self.assertEqual(plan.index.tolist(), [0, 1, 2])
        chance, roads = plan.traffic(self.chance)
        # trục A: w = 400·1·1 và 200·1·0,5 → (400·p1 + 100·p2) / 500
        np.testing.assert_allclose(chance, [0.32, 0.2, 0.32, 0.16])
        self.assertEqual(roads, ["A"])
        # M2 bỏ hệ số vòng: w = 400, 200, 100·0,4 = 40 → (400·0,6 + 0 + 40·1) / 640
        self.assertAlmostEqual(plan.share(self.chance), 280 / 640)

    def test_no_axis_uses_every_segment_and_names_no_road(self):
        chance, roads = area.AreaPlan(self.segments.assign(street_name=None), 10.8, 106.7, self.settings).traffic(self.chance)
        weights = np.array([400, 100, 20])
        np.testing.assert_allclose(chance, weights @ self.chance / weights.sum())
        self.assertEqual(roads, [])

    def test_area_without_segments_is_empty_not_an_error(self):
        self.assertTrue(area.AreaPlan(self.segments, 10.5, 106.5, self.settings).empty)

    def test_area_thresholds(self):
        levels = [area.area_level(s, TRAIN["m2_area"]) for s in (0.149, 0.15, 0.35, 0.351)]
        self.assertEqual(levels, ["LOW", "MEDIUM", "MEDIUM", "HIGH"])


class ConfidenceTest(unittest.TestCase):
    def test_basis(self):
        def basis(slot=20, ready=True, count=5, complete=True):
            return confidence.basis_of(slot, TRAIN["slots"], model_ready=ready, segment_count=count, inputs_complete=complete)
        self.assertEqual([basis(11), basis(46), basis(12), basis(45)], ["NO_TRAINING_DATA"] * 2 + ["MODEL"] * 2)
        self.assertEqual([basis(ready=False), basis(count=0), basis(complete=False)], ["BASELINE", "BASELINE", "MODEL_PARTIAL"])

    def test_confidence_never_high(self):
        def trust(basis="MODEL", observed=100, source="wikidata", holiday=False):
            return confidence.confidence_of(basis, TRAIN["confidence"], observed_segments=observed,
                                            coordinate_source=source, holiday=holiday)
        self.assertEqual(trust(), "MEDIUM")
        self.assertIsNone(trust("NO_TRAINING_DATA"))
        for case in (trust("BASELINE"), trust("MODEL_PARTIAL"), trust(observed=49), trust(source="nominatim"),
                     trust(source="snapshot"), trust(holiday=True)):
            self.assertEqual(case, "LOW")


class LocationTest(unittest.TestCase):
    def test_rings_do_not_overlap_and_any_coordinate_works(self):
        step = 1 / 111_195
        points = pd.DataFrame([("school", 10.8 + 100 * step, 106.7, 0.0), ("school", 10.8 + 900 * step, 106.7, 0.0),
                               ("school", 10.8 + 2100 * step, 106.7, 0.0), ("road_primary", 10.8, 106.7, 1500.0)],
                              columns=["kind", "lat", "lon", "length_m"])
        row = LocationIndex(points, TRAIN, ["school", "market"]).features(10.8, 106.7).iloc[0]
        self.assertEqual((row["school_800m"], row["school_2km"], row["market_2km"]), (1, 1, 0))
        self.assertEqual((row["road_km_primary_2km"], row["road_km_tertiary_2km"]), (1.5, 0))


class HolidayTest(unittest.TestCase):
    def test_ranges_are_ordered_dates(self):
        for item in load_yaml("holidays.yaml")["holidays"]:
            self.assertIsInstance(item["start"], date)
            self.assertLessEqual(item["start"], item["end"])


if __name__ == "__main__":
    unittest.main()
