"""D7a: tải bộ dữ liệu kẹt xe TP.HCM và đo độ phủ quanh từng ga."""
import csv
import io
import zipfile
from collections import Counter, defaultdict

from . import stations
from .common import CrawlError, get, meters, path, read_csv, record, write_atomic


def run(config, force=False):
    settings = config["kaggle_hcmc"]
    folder = path(settings["output"])
    for name, spec in settings["files"].items():
        target = folder / name
        if target.exists() and not force:
            print(f"Bỏ qua {name}: đã có (dùng --force để tải lại)")
            continue
        url = f"{settings['base_url']}/{name}"
        data = unpack(get(config, url).content, name, spec["bytes"])
        header = next(csv.reader(io.StringIO(data[:4096].decode("utf-8-sig", "ignore"))))
        if header != spec["columns"]:
            raise CrawlError(f"{name}: cột khác cấu hình, nhận được {header}")
        write_atomic(target, data)
        record(folder, name, source=url, license="CC0 (theo trang Kaggle)")
        print(f"Đã tải {name}: {len(data):,} byte")


def unpack(data, name, expected_bytes):
    """Kaggle trả file lớn dưới dạng zip. Chỉ đọc đúng file cần, vào bộ nhớ, và chặn file phình to bất thường."""
    if data[:2] == b"PK":
        with zipfile.ZipFile(io.BytesIO(data)) as archive:
            if archive.namelist() != [name] or archive.getinfo(name).file_size != expected_bytes:
                raise CrawlError(f"{name}: nội dung file nén khác cấu hình")
            data = archive.read(name)
    if len(data) != expected_bytes:
        raise CrawlError(f"{name}: {len(data)} byte, cấu hình ghi {expected_bytes}; Kaggle có thể đã đổi phiên bản")
    return data


def check(config):
    settings = config["kaggle_hcmc"]
    train = path(settings["output"]) / "train.csv"
    if not train.exists():
        print("D7a: chưa tải. Chạy: python -m crawl kaggle")
        return
    radius = settings["coverage_radius_m"]
    all_stations = stations.load(config)
    nearby = {}                       # đoạn đường -> các ga trong bán kính
    rows, segments, los, dates = Counter(), defaultdict(set), Counter(), []
    for row in read_csv(train):
        segment = row["segment_id"]
        if segment not in nearby:
            lat = (float(row["lat_snode"]) + float(row["lat_enode"])) / 2
            lon = (float(row["long_snode"]) + float(row["long_enode"])) / 2
            nearby[segment] = [s["code"] for s in all_stations if meters(lat, lon, s["lat"], s["lon"]) <= radius]
        los[row["LOS"]] += 1
        dates.append(row["date"])
        for code in nearby[segment]:
            rows[code] += 1
            segments[code].add(segment)
    print(f"D7a: {len(dates):,} quan sát, {len(nearby):,} đoạn đường, từ {min(dates)} đến {max(dates)}")
    print("     Nhãn LOS: " + ", ".join(f"{k}={v:,}" for k, v in sorted(los.items())))
    ranges = config["weather"]["ranges"]
    if not any(str(r["start"]) <= min(dates) and max(dates) <= str(r["end"]) for r in ranges):
        print("     CẢNH BÁO: weather.ranges chưa phủ hết khoảng ngày này")
    print(f"     Độ phủ trong {radius} m quanh ga:")
    for s in all_stations:
        print(f"       {s['code']} {s['name']:<20} {len(segments[s['code']]):>5} đoạn {rows[s['code']]:>7,} quan sát")
