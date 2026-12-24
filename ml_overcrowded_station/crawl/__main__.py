"""Chạy từ thư mục ml_overcrowded_station: python -m crawl <lệnh>"""
import argparse
import sys

from . import coords, kaggle_hcmc, osm, stations, tomtom, validate, weather
from .common import CrawlError, load_yaml, path


def check(config):
    kaggle_hcmc.check(config)
    for label, key in (("F2 thời tiết", "weather"), ("F1 OSM", "osm")):
        print(f"{label}: {count(config[key]['output'])} file")
    for key in ("flow", "incidents"):
        print(f"D7b TomTom {key}: {count(config['tomtom'][key]['output'])} ngày dữ liệu")


def count(folder):
    root = path(folder)
    return sum(1 for f in root.iterdir() if f.is_file() and f.name != "manifest.json") if root.exists() else 0


def main():
    parser = argparse.ArgumentParser(prog="python -m crawl", description="Thu thập dữ liệu cho mô hình dự báo kẹt xe và mức đông quanh ga")
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("validate", help="kiểm tra các file cấu hình, không gọi mạng")
    commands.add_parser("stations", help="cập nhật ga và tuyến quy hoạch từ backend").add_argument(
        "--from-file", help="đọc JSON của /public/map/master-plan đã lưu thay vì gọi backend")
    coords_parser = commands.add_parser("coords", help="tọa độ ga quy hoạch từ Wikidata, OSM, Nominatim")
    coords_parser.add_argument("--offline", action="store_true", help="chỉ dùng OSM đã tải và bộ đệm Nominatim")
    coords_parser.add_argument("--sql", nargs="?", const="proposals/planned_station_coordinates.sql",
                               help="ghi migration đề xuất (mặc định proposals/planned_station_coordinates.sql); không ghi vào Flyway")
    for name, text in (("kaggle", "D7a: kẹt xe TP.HCM, 38,5 MB"), ("weather", "F2: thời tiết lịch sử"),
                       ("osm", "F1: đặc điểm quanh ga, tải 336 MB ở lần đầu")):
        commands.add_parser(name, help=text).add_argument("--force", action="store_true", help="tải lại")
    commands.add_parser("tomtom", help="D7b: một lượt đo, gọi bằng cron").add_argument(
        "--dry-run", action="store_true", help="chỉ in lịch đo và hạn mức")
    commands.add_parser("check", help="báo cáo dữ liệu đã có và độ phủ quanh ga")
    args = parser.parse_args()
    config = load_yaml("crawl.yaml")
    try:
        match args.command:
            case "validate": validate.run(config)
            case "stations": stations.refresh(config, args.from_file)
            case "coords": coords.run(config, args.offline, args.sql)
            case "kaggle": kaggle_hcmc.run(config, args.force)
            case "weather": weather.run(config, args.force)
            case "osm": osm.run(config, args.force)
            case "tomtom": tomtom.run(config, args.dry_run)
            case "check": check(config)
    except CrawlError as error:
        sys.exit(f"Lỗi: {error}")


if __name__ == "__main__":
    main()
