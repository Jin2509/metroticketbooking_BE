"""Test offline cho crawler: python -m unittest discover tests"""
import contextlib
import io
import json
import tempfile
import unittest
import zipfile
from datetime import datetime, timedelta
from pathlib import Path
from unittest import mock
from zoneinfo import ZoneInfo

from crawl import common, kaggle_hcmc, osm, stations, tomtom, validate

VN = ZoneInfo("Asia/Ho_Chi_Minh")


class CrawlTest(unittest.TestCase):
    def setUp(self):
        self.config = common.load_yaml("crawl.yaml")
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.tmp = Path(folder.name)

    def quiet(self, function, *args, **kwargs):
        with contextlib.redirect_stdout(io.StringIO()) as out:
            function(*args, **kwargs)
        return out.getvalue()

    def use_snapshot(self, count=24, planned=0):
        """Bản chụp ga cố định để test không phụ thuộc số ga thật trong configs/stations.csv."""
        file = self.tmp / "stations.csv"
        rows = [{"code": f"ST{i:03d}", "name": f"Ga {i}", "lat": 10.75 + i / 1000, "lon": 106.65 + i / 1000,
                 "lines": "L1" if i <= count else "L9", "lines_operating": "L1" if i <= count else "",
                 "operating": int(i <= count), "is_terminal": 0, "is_interchange": 0}
                for i in range(1, count + planned + 1)]
        file.write_text(stations.to_csv(stations.FIELDS, rows), encoding="utf-8")
        self.config["stations"]["snapshot"] = str(file)
        self.config["stations"]["coords"] = None      # tọa độ đã đối chiếu là của ga thật, không áp cho ga giả

    def enable_tomtom(self):
        self.use_snapshot()
        settings = self.config["tomtom"]
        settings.update(enabled=True, terms_reviewed_by="test", terms_reviewed_at="2026-01-01",
                        quota_file=str(self.tmp / "quota.json"))
        settings["flow"]["output"] = str(self.tmp / "flow")
        settings["incidents"]["output"] = str(self.tmp / "incidents")
        return settings

    def test_config_is_consistent(self):
        self.quiet(validate.run, self.config)

    def test_full_month_stays_within_quota_even_with_more_stations(self):
        settings = self.config["tomtom"]
        for kind, wanted in (("flow", 40), ("incidents", 1)):
            part, used, now = settings[kind], 0, datetime(2027, 1, 1, tzinfo=VN)
            measured_slots = 0
            while now.month == 1:
                if tomtom.due_slot(now, part, settings["window"]):
                    spent = min(wanted, tomtom.budget(now, used, part, settings["window"]))
                    measured_slots += spent > 0
                    used += spent
                now += timedelta(minutes=part["interval_minutes"])
            self.assertLessEqual(used, part["monthly_limit"])
            self.assertEqual(measured_slots, 31 * len(tomtom.slots(part, settings["window"])))

    def test_tomtom_is_off_until_terms_are_reviewed(self):
        with mock.patch("crawl.tomtom.get") as get, self.assertRaises(common.CrawlError):
            tomtom.run(self.config)
        get.assert_not_called()

    def test_tomtom_measures_once_per_slot_and_keeps_errors(self):
        settings = self.enable_tomtom()
        calls = []

        def fake_get(config, url, params, max_attempts):
            calls.append(url)
            if len(calls) == 1:
                raise common.CrawlError("HTTP 500")
            return mock.Mock(json=lambda: {"ok": True})

        with mock.patch("crawl.tomtom.get", fake_get), mock.patch("crawl.tomtom.secret", return_value="SECRET"):
            for minute in (0, 5):       # lần chạy thứ hai vẫn trong cùng mốc
                self.quiet(tomtom.run, self.config, now=datetime(2027, 1, 4, 7, minute, tzinfo=VN))
            self.quiet(tomtom.run, self.config, now=datetime(2027, 1, 4, 23, 0, tzinfo=VN))
        self.assertEqual(len(calls), 25)
        text = (Path(settings["flow"]["output"]) / "2027-01-04.jsonl").read_text()
        rows = [json.loads(line) for line in text.splitlines()]
        self.assertEqual(len({row["station"] for row in rows}), 24)
        self.assertEqual(sum("error" in row for row in rows), 1)
        self.assertNotIn("SECRET", text)

    def test_tomtom_rotates_points_when_quota_is_short(self):
        settings = self.enable_tomtom()
        settings["flow"]["monthly_limit"] = 31 * 26 * 12     # đủ cho nửa số ga mỗi mốc
        ok = mock.Mock(json=lambda: {})
        with mock.patch("crawl.tomtom.get", return_value=ok), mock.patch("crawl.tomtom.secret", return_value="x"):
            for hour in (7, 8):
                self.quiet(tomtom.run, self.config, now=datetime(2027, 1, 1, hour, 0, tzinfo=VN))
        lines = (Path(settings["flow"]["output"]) / "2027-01-01.jsonl").read_text().splitlines()
        self.assertEqual(len({json.loads(line)["station"] for line in lines}), 24)

    def test_request_errors_do_not_leak_the_key(self):
        error = common.requests.ConnectionError("https://x/?key=SECRET")
        with mock.patch("crawl.common.requests.get", side_effect=error), self.assertRaises(common.CrawlError) as raised:
            common.get(self.config, "https://x/", {"key": "SECRET"}, max_attempts=1)
        self.assertNotIn("SECRET", str(raised.exception))

    def test_unpack_accepts_only_the_expected_file(self):
        def archive(name):
            buffer = io.BytesIO()
            with zipfile.ZipFile(buffer, "w") as z:
                z.writestr(name, b"a,b\n")
            return buffer.getvalue()

        self.assertEqual(kaggle_hcmc.unpack(archive("x.csv"), "x.csv", 4), b"a,b\n")
        for data, size in ((archive("../x.csv"), 4), (archive("x.csv"), 5), (b"a,b", 4)):
            with self.assertRaises(common.CrawlError):
                kaggle_hcmc.unpack(data, "x.csv", size)

    def test_coverage_counts_segments_near_a_station(self):
        settings = self.config["kaggle_hcmc"]
        settings["output"] = str(self.tmp)
        columns = settings["files"]["train.csv"]["columns"]
        station = stations.load(self.config)[0]
        far = {"lat_snode": 10.0, "lat_enode": 10.0, "long_snode": 106.0, "long_enode": 106.0}
        here = {"lat_snode": station["lat"], "lat_enode": station["lat"],
                "long_snode": station["lon"], "long_enode": station["lon"]}
        lines = [",".join(columns)]
        for segment, place in (("1", here), ("1", here), ("2", far)):
            row = {"segment_id": segment, "date": "2020-08-01", "LOS": "A", **place}
            lines.append(",".join(str(row.get(c, "")) for c in columns))
        (self.tmp / "train.csv").write_text("\n".join(lines))
        out = self.quiet(kaggle_hcmc.check, self.config)
        self.assertRegex(out, r"ST001 Bến Thành\s+1 đoạn\s+2 quan sát")
        self.assertRegex(out, r"ST014 .*\s0 đoạn\s+0 quan sát")

    def test_osm_counts_only_what_is_near_a_station(self):
        file = self.tmp / "mini.osm"
        file.write_text("""<osm version="0.6">
          <node id="1" lat="10.7709" lon="106.6977"><tag k="amenity" v="school"/></node>
          <node id="2" lat="10.7719" lon="106.6977"/>
          <node id="3" lat="10.9900" lon="106.6977"><tag k="amenity" v="school"/></node>
          <node id="4" lat="10.7711" lon="106.6979"><tag k="office" v="it"/></node>
          <way id="9"><nd ref="1"/><nd ref="2"/><tag k="highway" v="primary"/></way></osm>""")
        result = osm.extract(file, stations.load(self.config), self.config["osm"])
        self.assertEqual(result["ST001"]["poi"]["school"], 1)
        self.assertEqual(result["ST001"]["poi"]["office"], 1)
        self.assertAlmostEqual(result["ST001"]["road_m"]["primary"], 111, delta=1)
        self.assertEqual(sum(result["ST014"]["poi"].values()), 0)

    def test_new_station_from_api_gets_a_measuring_point(self):
        def stop(code, order):
            return {"stationCode": code, "order": order}

        def item(code, status="ACTIVE"):
            return {"code": code, "name": code, "latitude": 10.8, "longitude": 106.7, "status": status,
                    "lineCodes": ["L"], "interchange": False}

        network = {"lines": [{"stops": [stop("NEW", 2), stop("A", 1)]}], "stations": [item("A"), item("NEW"), item("OFF", "INACTIVE")]}
        self.config["stations"]["snapshot"] = str(self.tmp / "stations.csv")
        self.config["stations"]["lines_snapshot"] = str(self.tmp / "lines.csv")
        with mock.patch("crawl.stations.get", return_value=mock.Mock(json=lambda: network)):
            self.assertIn("NEW", self.quiet(stations.refresh, self.config))
        self.assertEqual([p["station"] for p in stations.traffic_points(self.config)], ["A", "NEW"])


    def test_master_plan_keeps_planned_lines_and_marks_what_is_operating(self):
        def stop(code, order):
            return {"stationCode": code, "order": order}

        def item(code, lines, served):
            return {"code": code, "name": f"Ga {code}", "latitude": 10.8, "longitude": 106.7, "status": "ACTIVE",
                    "interchange": len(lines) > 1, "lineCodes": lines, "operatingLineCodes": served}

        plan = {"lines": [
            {"code": "BTS-01", "lineNumber": "1", "name": "A - B", "status": "ACTIVE", "operating": True,
             "stationCount": 2, "totalDistanceKm": 1.2, "openedAt": "2024-12-22", "stops": [stop("A", 1), stop("B", 2)]},
            {"code": "BTS-03A", "lineNumber": "3A", "name": "A - C", "status": "PLANNED", "operating": False,
             "stationCount": 2, "totalDistanceKm": 2.0, "expectedOpenYear": 2035, "stops": [stop("A", 1), stop("C", 2)]}],
            "stations": [item("A", ["BTS-01", "BTS-03A"], ["BTS-01"]), item("B", ["BTS-01"], ["BTS-01"]),
                         item("C", ["BTS-03A"], [])]}
        self.config["stations"].update(snapshot=str(self.tmp / "stations.csv"), lines_snapshot=str(self.tmp / "lines.csv"))
        source = self.tmp / "plan.json"
        source.write_text(json.dumps(plan), encoding="utf-8")
        self.quiet(stations.refresh, self.config, str(source))

        rows = {row["code"]: row for row in stations.load(self.config)}
        self.assertEqual(set(rows), {"A", "B", "C"})
        self.assertFalse(rows["C"]["operating"])
        self.assertEqual(rows["A"]["lines_operating"], "BTS-01")
        lines = {line["code"]: line for line in stations.load_lines(self.config)}
        self.assertEqual((lines["BTS-03A"]["operating"], lines["BTS-03A"]["expected_open_year"]), (False, "2035"))
        self.assertEqual([p["station"] for p in stations.traffic_points(self.config, operating_only=True)], ["A", "B"])
        self.config["coords"]["output"] = str(self.tmp / "station_coords.csv")   # tọa độ đối chiếu là của ga thật
        self.quiet(validate.run, self.config)

    def test_tomtom_can_skip_planned_stations(self):
        self.use_snapshot(count=3, planned=2)
        self.assertEqual(len(stations.traffic_points(self.config)), 5)
        self.config["tomtom"]["include_planned_stations"] = False
        with mock.patch("crawl.tomtom.plan") as plan:
            tomtom.run(self.config, dry_run=True)
        self.assertEqual(len(plan.call_args.args[2]), 3)


if __name__ == "__main__":
    unittest.main()
