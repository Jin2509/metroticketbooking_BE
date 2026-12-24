# ml_overcrowded_station

Mô hình dự báo **kẹt xe** (M1) và **mức đông khu vực** (M2) trong bán kính 2 km quanh mỗi ga metro TP.HCM, chạy lại hằng ngày. Không dự báo độ đông khách trong ga. Kế hoạch: `chatbot.md` (Phần A, mục 1–3.6) ở thư mục gốc.

Tách khỏi `chatbot-ml/` (tối ưu chatbot) từ 20/12/2026. Hai thư mục chỉ dùng chung bản chụp sơ đồ quy hoạch `configs/stations.csv`, `configs/lines.csv`; file này chỉ cập nhật ở đây.

**Trạng thái (25/12/2026):** đã train M1, M2 và chạy thử dự báo cho 64/64 ga. **M1 chưa đạt tiêu chí** (recall 0,657 < 0,70; ECE 0,202 > 0,08), nên bản chạy hằng ngày dùng mốc trung vị với độ tin cậy `LOW`. Số đo và việc cần quyết định: [eval/reports/README.md](eval/reports/README.md).

Chưa nối vào backend thật: kết quả (số đánh giá, migration đề xuất trong `proposals/`) chỉ đưa vào backend khi đạt tiêu chí `chatbot.md` mục 3.3 và nhóm đồng ý.

## Cài đặt

```bash
cd ml_overcrowded_station
python3 -m venv .venv
.venv/bin/pip install -r requirements.txt
```

LightGBM trên macOS cần `libomp`. Cài bằng `brew install libomp`, hoặc dùng bản đi kèm scikit-learn trong venv:

```bash
install_name_tool -add_rpath @loader_path/../../sklearn/.dylibs .venv/lib/python3.13/site-packages/lightgbm/lib/lib_lightgbm.dylib && codesign -f -s - .venv/lib/python3.13/site-packages/lightgbm/lib/lib_lightgbm.dylib
```

## Lệnh

Chạy từ thư mục `ml_overcrowded_station`, dạng `.venv/bin/python -m crawl <lệnh>`:

| Lệnh | Việc | Dung lượng |
|---|---|---|
| `validate` | Kiểm tra các file cấu hình | Không gọi mạng |
| `stations` | Cập nhật ga và tuyến theo sơ đồ tổng quát quy hoạch từ backend (backend phải đang chạy; hoặc `--from-file` đọc JSON đã lưu) | Nhỏ |
| `coords` | Tọa độ ga quy hoạch: đối chiếu Wikidata, OSM, Nominatim; `--sql` ghi migration đề xuất vào `proposals/` (không vào Flyway); `--offline` không gọi mạng, bỏ qua Wikidata, ghi ra `data/interim/station_coords_offline.csv` để thử | Nhỏ; cần file OSM của lệnh `osm` |
| `kaggle` | D7a: kẹt xe TP.HCM | 38,5 MB sau giải nén |
| `weather` | Thời tiết lịch sử 07/2020–05/2021 | Nhỏ |
| `osm` | Đặc điểm quanh ga | 336 MB ở lần đầu |
| `tomtom --dry-run` | In lịch đo và hạn mức | Không gọi mạng |
| `tomtom` | Một lượt đo | Tối đa 25 request |
| `check` | Báo cáo dữ liệu đã có và độ phủ quanh ga | Không gọi mạng |

Đã có file thì lệnh tự bỏ qua; thêm `--force` để tải lại. Mỗi thư mục trong `data/raw` có `manifest.json` ghi nguồn, giấy phép, thời điểm tải và mã băm.

## Thứ tự chạy lần đầu

```bash
.venv/bin/python -m crawl validate
.venv/bin/python -m crawl stations      # hoặc --from-file khi backend không chạy
.venv/bin/python -m crawl kaggle        # D7a
.venv/bin/python -m crawl weather       # F2
.venv/bin/python -m crawl osm           # F1, tải 336 MB lần đầu
.venv/bin/python -m crawl coords        # tọa độ ga quy hoạch (dùng file OSM vừa tải)
.venv/bin/python -m crawl osm           # tính lại đặc trưng quanh ga trên tọa độ mới
.venv/bin/python -m crawl check         # độ phủ D7a quanh từng ga
```

## Train và dự báo

| Lệnh | Việc |
|---|---|
| `python -m train.train_traffic --split t1` | Train và chấm theo thời gian |
| `python -m train.train_traffic --split t2` | Chấm trên cụm ga chưa thấy (`configs/folds.yaml`) |
| `python -m train.train_traffic` | Chấm T1, T2 rồi train bản cuối; ghi `models/` và báo cáo trong `eval/reports/`. Khoảng 40 giây |
| `python -m src.forecast.run_daily [--date YYYY-MM-DD] [--no-weather]` | Dự báo 7 ngày cho mọi ga, ghi `data/forecasts/<ngày>/`. Không ghi DB, không gọi backend |

| File | Nội dung |
|---|---|
| `src/forecast/dataset.py`, `location.py`, `features.py` | Nhãn, giờ Việt Nam, đặc trưng vị trí và thời tiết |
| `src/forecast/splits.py`, `baseline.py`, `traffic.py`, `area.py` | Chia tập, mốc trung vị, M1, M2 |
| `src/forecast/predict.py`, `confidence.py`, `run_daily.py` | Dự báo, độ tin cậy, chạy hằng ngày |
| `configs/train.yaml`, `folds.yaml`, `holidays.yaml` | Tham số, cụm ga T2, ngày lễ (cập nhật khi có lịch nghỉ chính thức) |

`run_daily` chỉ dùng M1 khi báo cáo ghi `M1_PASS`; hiện tại dùng mốc trung vị.

## Bật đo TomTom

1. Đọc điều khoản TomTom, xác nhận được **lưu** và **train** trên dữ liệu.
2. Điền `enabled: true`, `terms_reviewed_by`, `terms_reviewed_at` trong `configs/crawl.yaml`.
3. Sao chép `.env.example` thành `.env`, điền `TOMTOM_API_KEY`.
4. Thêm vào crontab. Máy phải bật liên tục trong 06:00–21:00, nên đặt trên server:

```
*/15 * * * * cd /duong/dan/ml_overcrowded_station && .venv/bin/python -m crawl tomtom >> data/interim/tomtom.log 2>&1
```

Crawler tự đếm hạn mức tháng trên máy đang chạy. Dùng chung khóa ở nhiều máy thì bộ đếm không còn đúng.

## Ga và tuyến theo quy hoạch

Dữ liệu train bám theo **sơ đồ tổng quát quy hoạch** Metro TP.HCM (API `/api/v1/public/map/master-plan`), gồm cả tuyến chưa khai thác (3A, 3B, 4, 4B, 5, 6...), không chỉ tuyến đang chạy:

- `configs/stations.csv`: mọi ga. `lines` là mọi tuyến đi qua ga, `lines_operating` chỉ tuyến đang khai thác, `operating = 1` khi khách đi được.
- `configs/lines.csv`: mọi tuyến kèm trạng thái (`ACTIVE`, `UNDER_CONSTRUCTION`, `PLANNED`, `INACTIVE`), `operating`, năm dự kiến khai thác, ngày khai thác.
- `chatbot-ml` đọc hai file này để sinh D3 (tên gọi khác của ga/tuyến cho chatbot); không có bản sao ở đó.

Khi admin đưa một tuyến vào khai thác trên website, chạy lại `stations` ở đây, rồi `python -m prep gazetteer` trong `chatbot-ml`: cột `operating` đổi theo, không phải sửa tay. Muốn chỉ dùng ga đang khai thác thì lọc `operating = 1`; TomTom chỉ đo ga đang khai thác khi đặt `include_planned_stations: false`.

## Tọa độ ga quy hoạch

Ga tuyến 3A, 3B, 4, 4B, 5, 6 được seed (V33) với tọa độ **ước lượng**. Lệnh `coords` tìm tọa độ tốt hơn cho từng ga, theo thứ tự ưu tiên:

| Nguồn | Lấy gì | Tin cậy |
|---|---|---|
| `manual` | `configs/station_coords_manual.csv`: người đã đối chiếu trên bản đồ, bắt buộc có `source_url` và `checked_by` | HIGH |
| `wikidata` | Tọa độ mục ga thuộc Metro TP.HCM (SPARQL) | MEDIUM; HIGH khi khớp OSM trong 300 m |
| `osm` | Ga metro (đang chạy, đang xây, quy hoạch) trong bản trích xuất Geofabrik | MEDIUM |
| `nominatim` | Địa danh trùng tên ga (chợ, công viên, giao lộ, con đường), bỏ tâm phường/quận | LOW |
| `current` | Giữ tọa độ ước lượng | LOW |

Các chốt chặn:
- Nguồn lệch quá 3 km so với tọa độ hiện có (Nominatim: 1,5 km) thì không tự dùng, ghi `review = 1` để người duyệt.
- Trùng tên nhưng cách hơn 10 km thì coi là nơi khác, chỉ ghi chú.
- Hai ga khác nhau rơi gần nhau dưới 300 m thì cũng phải duyệt.
- Mục Wikidata ghi tuyến khác hẳn tuyến của ga thì bỏ.

Kết quả nằm ở `configs/station_coords.csv`, có nguồn, mã tham chiếu (`Q…`, `node/…`, `way/…`), độ tin cậy và độ lệch. Các lệnh `osm`, `tomtom`, `check` tự dùng tọa độ này cho ga không cần duyệt.

**Đưa vào DB (chỉ khi nhóm duyệt):** `coords --sql` sinh migration **đề xuất** vào `proposals/planned_station_coordinates.sql`, không vào Flyway. Khi duyệt xong mới chép thành `V<n>__...sql` trong `src/main/resources/db/migration`. Migration chỉ dời ga chưa khai thác, chỉ khi tọa độ trong DB vẫn là giá trị ước lượng cũ (admin đã sửa thì giữ), và tính lại quãng đường các đoạn liên quan trên tuyến chưa khai thác. Đã thử trên Postgres cục bộ: dời đúng, chạy lại không đổi gì thêm, giữ tọa độ admin đã sửa.

**Duyệt tay:** mở `station_coords.csv`, lọc `review = 1`, kiểm tra trên openstreetmap.org, rồi ghi dòng vào `station_coords_manual.csv` và chạy lại `coords`. Ga chỉ có nguồn `nominatim` hoặc `current` là gần đúng: nhà ga quy hoạch nằm gần địa danh mang tên nó, nhưng chưa phải vị trí chốt trong hồ sơ dự án.

Tuyến 1 là phép kiểm chứng: tọa độ Wikidata và OSM khớp nhau, và lệch 6–116 m so với tọa độ thật trong DB.

## Khi thêm ga mới

Chạy `stations`, `coords`, rồi `osm` ở đây; sau đó `python -m prep gazetteer` trong `chatbot-ml`. Ga mới được đo ngay tại tọa độ ga; muốn đo đúng đường dẫn vào ga thì thêm dòng vào `configs/traffic_points.csv`.

## Test

```bash
.venv/bin/python -m unittest discover tests
```
