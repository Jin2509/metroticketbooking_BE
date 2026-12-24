"""Test offline cho phần chuẩn bị dữ liệu chatbot: python -m unittest discover tests"""
import contextlib
import io
import json
import tempfile
import unittest
from pathlib import Path

from prep import common, gazetteer, validate

STATION_FIELDS = "code,name,lat,lon,lines,lines_operating,operating,is_terminal,is_interchange"
LINE_FIELDS = ("code,line_number,name,status,operating,color_hex,station_count,length_km,planned_length_km,"
               "planned_station_count,expected_open_year,opened_at")


class PrepTest(unittest.TestCase):
    def setUp(self):
        self.config = common.load_yaml("prep.yaml")
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.tmp = Path(folder.name)

    def quiet(self, function, *args):
        with contextlib.redirect_stdout(io.StringIO()) as out:
            function(*args)
        return out.getvalue()

    def test_config_is_consistent(self):
        self.quiet(validate.run, self.config)

    def test_master_plan_is_read_from_the_forecast_project(self):
        self.assertIn("ml_overcrowded_station", self.config["master_plan"]["stations"])
        self.assertTrue(common.load_stations(self.config))

    def test_aliases_drop_diacritics_and_use_common_abbreviations(self):
        aliases = gazetteer.station_aliases("Bến xe Suối Tiên", "ST014")
        self.assertIn("ben xe suoi tien", aliases)
        self.assertIn("BX Suối Tiên", aliases)
        self.assertIn("ga bx suoi tien", aliases)
        self.assertEqual(gazetteer.unaccent("Đại học Quốc gia"), "Dai hoc Quoc gia")

    def test_planned_lines_get_aliases_and_keep_their_status(self):
        (self.tmp / "stations.csv").write_text("\n".join([
            STATION_FIELDS,
            "A,Ga A,10.8,106.7,BTS-01;BTS-03A,BTS-01,1,1,1",
            "B,Ga B,10.8,106.7,BTS-01,BTS-01,1,1,0",
            "C,Ga C,10.8,106.7,BTS-03A,,0,1,0"]) + "\n", encoding="utf-8")
        (self.tmp / "lines.csv").write_text("\n".join([
            LINE_FIELDS,
            "BTS-01,1,A - B,ACTIVE,1,#00AEEF,2,1.2,,,,2024-12-22",
            "BTS-03A,3A,A - C,PLANNED,0,#E4007F,2,2.0,,,2035,"]) + "\n", encoding="utf-8")
        self.config["master_plan"] = {"stations": str(self.tmp / "stations.csv"), "lines": str(self.tmp / "lines.csv")}
        self.config["gazetteer"]["output"] = str(self.tmp / "d3")
        self.quiet(gazetteer.build, self.config)
        items = [json.loads(line) for line in (self.tmp / "d3" / "lines.jsonl").read_text().splitlines()]
        planned = next(item for item in items if item["code"] == "BTS-03A")
        self.assertEqual(planned["canonical"], "Tuyến 3A")
        self.assertIn("tuyen 3a", planned["aliases"])
        self.assertFalse(planned["operating"])
        self.assertEqual((planned["stations"], planned["expected_open_year"]), (["A", "C"], 2035))


if __name__ == "__main__":
    unittest.main()
