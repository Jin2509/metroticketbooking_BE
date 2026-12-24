"""Tọa độ ga quy hoạch: khớp tên, chọn nguồn, chặn nguồn lệch xa, sinh SQL an toàn. Không gọi mạng."""
import tempfile
import unittest
from pathlib import Path

from crawl import common, coords, stations


def station(code="L3A-10", name="Tân Kiên", lat=10.712, lon=106.585, lines="BTS-03A", operating=False):
    return {"code": code, "name": name, "lat": lat, "lon": lon, "lines": lines, "operating": operating}


def item(names, lat, lon, ref="Q1", lines=(), status="operating"):
    return {"names": names, "lat": lat, "lon": lon, "ref": ref, "lines": set(lines), "status": status}


class CoordsTest(unittest.TestCase):
    def setUp(self):
        self.config = common.load_yaml("crawl.yaml")
        self.settings = self.config["coords"]

    def test_names_match_across_diacritics_typos_and_prefixes(self):
        self.assertTrue(coords.same_name("Bà Queo", "Ga Bà Quẹo"))
        self.assertTrue(coords.same_name("Văn Thánh", "Ga Công viên Văn Thánh"))
        self.assertTrue(coords.same_name("Bến xe Suối Tiên", "BX Suối Tiên"))
        self.assertTrue(coords.same_name("Ngã sáu Cộng Hòa", "Ngã 6 Cộng Hòa"))
        self.assertFalse(coords.same_name("Tân Bình", "Tân Hưng"))
        # Một từ trùng không đủ: "Thành" nằm trong rất nhiều tên.
        self.assertFalse(coords.same_name("Thành", "Bến Thành"))

    def test_line_numbers_are_read_from_every_naming_style(self):
        self.assertEqual(coords.line_numbers(["Line 1 (Ho Chi Minh City Metro)", "BTS-03A", "Tuyến 3B"]),
                         {"1", "3a", "3b"})

    def test_item_on_another_line_is_not_used(self):
        tan_cang = station("ST005", "Tân Cảng", 10.7986, 106.7232, "BTS-01", True)
        wrong = item(["Ga Tân Cảng"], 10.80, 106.72, lines={"5"})
        right = item(["Ga Tân Cảng"], 10.7985, 106.7233, lines={"1", "5"})
        self.assertEqual(coords.candidates_for(tan_cang, [wrong], [])[0], [])
        self.assertEqual(coords.candidates_for(tan_cang, [right], [])[0], [right])

    def test_manual_wins_then_open_data_then_geocoder(self):
        s = station()
        manual = {"lat": "10.7139", "lon": "106.5893", "source_url": "https://example.test/ban-do", "note": ""}
        wd = [item(["Ga Tân Kiên"], 10.7130, 106.5880, "Q9")]
        self.assertEqual(coords.decide(s, manual, wd, [], [], self.settings)["source"], "manual")
        row = coords.decide(s, None, wd, [], [], self.settings)
        self.assertEqual((row["source"], row["confidence"], row["review"]), ("wikidata", "MEDIUM", 0))
        place = [{"lat": 10.7138, "lon": 106.5893, "ref": "way/1", "kind": "highway/primary"}]
        row = coords.decide(s, None, [], [], place, self.settings)
        self.assertEqual((row["source"], row["confidence"]), ("nominatim", "LOW"))

    def test_wikidata_and_osm_agreeing_gives_high_confidence(self):
        s = station()
        row = coords.decide(s, None, [item(["Tân Kiên"], 10.7130, 106.5880)],
                            [item(["Ga Tân Kiên"], 10.7131, 106.5882, "node/5", status="proposed")], [], self.settings)
        self.assertEqual(row["confidence"], "HIGH")
        self.assertIn("khớp", row["note"])

    def test_far_or_administrative_results_are_not_used(self):
        s = station()
        doubtful = [item(["Tân Kiên"], 10.748, 106.585, "Q7")]          # lệch ~4 km: có thể đúng, người duyệt
        row = coords.decide(s, None, doubtful, [], [], self.settings)
        self.assertEqual((row["source"], row["review"], row["lat"]), ("current", 1, 10.712))
        elsewhere = [item(["Tân Kiên"], 10.80, 106.70, "Q8")]          # ~16 km: nơi khác trùng tên
        row = coords.decide(s, None, elsewhere, [], [], self.settings)
        self.assertEqual((row["source"], row["review"]), ("current", 0))
        self.assertIn("là nơi khác", row["note"])
        ward = [{"lat": 10.7125, "lon": 106.5855, "ref": "relation/3", "kind": "boundary/administrative"}]
        row = coords.decide(s, None, [], [], ward, self.settings)
        self.assertEqual((row["source"], row["review"]), ("current", 0))

    def test_two_stations_on_the_same_point_need_review(self):
        rows = [coords.decide(station("A", "Một"), None, [], [], [], self.settings),
                coords.decide(station("B", "Hai", lat=10.7121), None, [], [], [], self.settings)]
        coords.flag_collisions(rows, self.settings["min_station_gap_m"])
        self.assertEqual([r["review"] for r in rows], [1, 1])

    def test_sql_only_moves_planned_reviewed_stations_and_keeps_admin_edits(self):
        moved = coords.decide(station(), None, [item(["Tân Kiên"], 10.7130, 106.5880, "Q9")], [], [], self.settings)
        operating = coords.decide(station("ST001", "Bến Thành", 10.7709, 106.6977, "BTS-01", True), None,
                                  [item(["Bến Thành"], 10.7707, 106.6977)], [], [], self.settings)
        sql = coords.to_sql([moved, operating])
        self.assertIn("('L3A-10', 10.712, 106.585, 10.713, 106.588)", sql)
        self.assertIn("s.latitude = f.old_lat AND s.longitude = f.old_lon", sql)
        self.assertIn("segment.status <> 'ACTIVE'", sql)
        self.assertNotIn("ST001", sql)
        self.assertIn("SELECT 1;", coords.to_sql([operating]))

    def test_osm_extract_finds_stations_under_construction_and_proposed(self):
        with tempfile.TemporaryDirectory() as folder:
            file = Path(folder) / "mini.osm"
            file.write_text("""<osm version="0.6">
              <node id="1" lat="10.7139" lon="106.5893"><tag k="railway" v="proposed"/><tag k="proposed" v="station"/>
                <tag k="name" v="Ga Tân Kiên"/></node>
              <node id="2" lat="10.80" lon="106.70"><tag k="railway" v="station"/><tag k="station" v="train"/>
                <tag k="name" v="Ga Sài Gòn"/></node>
              <node id="3" lat="10.781" lon="106.675"/><node id="4" lat="10.7812" lon="106.6752"/>
              <node id="5" lat="10.7814" lon="106.675"/>
              <way id="9"><nd ref="3"/><nd ref="4"/><nd ref="5"/><nd ref="3"/>
                <tag k="construction:railway" v="station"/><tag k="name:vi" v="Ga Hòa Hưng"/></way>
              <node id="6" lat="21.0" lon="105.8"><tag k="railway" v="station"/><tag k="station" v="subway"/>
                <tag k="name" v="Ga Hà Nội"/></node></osm>""")
            found = {f["names"][0]: f for f in coords.osm_stations(file, self.settings["bbox"])}
        self.assertEqual(set(found), {"Ga Tân Kiên", "Ga Hòa Hưng"})
        self.assertEqual(found["Ga Tân Kiên"]["status"], "proposed")
        self.assertEqual(found["Ga Hòa Hưng"]["status"], "construction")
        self.assertAlmostEqual(found["Ga Hòa Hưng"]["lat"], 10.78115, places=5)   # tâm các node của way

    def test_resolved_coordinates_replace_estimates_when_loading_stations(self):
        with tempfile.TemporaryDirectory() as folder:
            tmp = Path(folder)
            snapshot, resolved = tmp / "stations.csv", tmp / "coords.csv"
            snapshot.write_text(stations.to_csv(stations.FIELDS, [
                {"code": "L3A-10", "name": "Tân Kiên", "lat": 10.712, "lon": 106.585, "lines": "BTS-03A",
                 "lines_operating": "", "operating": 0, "is_terminal": 1, "is_interchange": 0},
                {"code": "L4-12", "name": "Phước Kiển", "lat": 10.704, "lon": 106.705, "lines": "BTS-04",
                 "lines_operating": "", "operating": 0, "is_terminal": 0, "is_interchange": 0}]), encoding="utf-8")
            good = coords.decide(station(), None, [item(["Tân Kiên"], 10.7130, 106.5880, "Q9")], [], [], self.settings)
            doubtful = coords.decide(station("L4-12", "Phước Kiển", 10.704, 106.705, "BTS-04"), None,
                                     [item(["Phước Kiển"], 10.66, 106.70)], [], [], self.settings)
            resolved.write_text(coords.to_csv([good, doubtful]), encoding="utf-8")
            self.config["stations"].update(snapshot=str(snapshot), coords=str(resolved))
            loaded = {s["code"]: s for s in stations.load(self.config)}
        self.assertEqual((loaded["L3A-10"]["lat"], loaded["L3A-10"]["coord_source"]), (10.713, "wikidata"))
        self.assertEqual((loaded["L4-12"]["lat"], loaded["L4-12"]["coord_source"]), (10.704, "snapshot"))


if __name__ == "__main__":
    unittest.main()
