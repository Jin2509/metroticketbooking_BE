"""F2: thời tiết lịch sử theo giờ từ Open-Meteo."""
import json

from .common import get, path, record, write_atomic


def run(config, force=False):
    settings = config["weather"]
    folder = path(settings["output"])
    for period in settings["ranges"]:
        for point in settings["points"]:
            name = f"{point['name']}_{period['start']}_{period['end']}.json"
            if (folder / name).exists() and not force:
                print(f"Bỏ qua {name}: đã có")
                continue
            data = get(config, settings["url"], {
                "latitude": point["lat"], "longitude": point["lon"],
                "start_date": str(period["start"]), "end_date": str(period["end"]),
                "hourly": ",".join(settings["hourly"]), "timezone": config["timezone"]}).json()
            write_atomic(folder / name, json.dumps(data))
            record(folder, name, source=settings["url"], license="CC BY 4.0 (Open-Meteo.com)")
            print(f"Đã tải {name}: {len(data['hourly']['time']):,} giờ")
