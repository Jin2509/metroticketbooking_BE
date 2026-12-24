# Datasheet: mô hình dự báo kẹt xe và mức đông quanh ga

| Mã | Thư mục | Nguồn | Giấy phép | Cách lấy | Trạng thái |
|---|---|---|---|---|---|
| D7a | `raw/d7a_kaggle_hcmc` | Kaggle, nhóm nghiên cứu ĐH Bách Khoa TP.HCM | CC0 theo trang Kaggle | `kaggle` | 20/12: đã tải đủ 5 file, đúng kích thước và cột. 33.441 quan sát, 10.027 đoạn, 03/07/2020–22/04/2021 |
| D7b | `raw/d7b_tomtom_flow`, `raw/d7b_tomtom_incidents` | TomTom | **Chưa xác nhận quyền lưu và train** | `tomtom` | Đang tắt |
| F1 | `raw/f1_osm` | OpenStreetMap qua Geofabrik | ODbL | `osm` | 20/12: đã tải (336 MB). 25/12: tính lại `station_context.json` với bán kính 2 km cho 64 ga |
| F2 | `raw/f2_open_meteo` | Open-Meteo | CC BY 4.0 | `weather` | 20/12: đã tải 3 điểm × 7.776 giờ (07/2020–05/2021) |
| Tọa độ ga | `configs/station_coords.csv` | Wikidata (CC0), OSM (ODbL), Nominatim (dữ liệu OSM, ODbL) | Ghi nguồn OSM | `coords` | 20/12: 22 ga theo Wikidata (14 HIGH), 23 theo Nominatim, 19 giữ ước lượng, 4 cần duyệt |
| Sơ đồ quy hoạch | `configs/stations.csv`, `configs/lines.csv` | Backend, `/api/v1/public/map/master-plan` | Dữ liệu nội bộ | `stations` | 20/12/2026: 64 ga, 8 tuyến (2 đang khai thác). `chatbot-ml` đọc lại để sinh D3 |

D6a (Seoul), D6b (New York), lượt soát vé và số liệu HURC1 đã bỏ từ 20/12: đó là lượt khách trong ga, nằm ngoài phạm vi.

## Lưu ý về bản chụp quy hoạch

- Tuyến và ga theo QĐ 568/QĐ-TTg (2013): 1, 2, 3A, 3B, 4, 4B, 5, 6. Toạ độ ga quy hoạch là **xấp xỉ** (xem mục dưới), quãng đường tính theo đường chim bay × 1,1; chỉ đủ để dựng sơ đồ và đặc trưng quanh ga, không dùng làm số liệu kỹ thuật.
- Bản chụp 20/12/2026 sinh từ migration V33 trên DB thử, với tuyến 2 ở trạng thái `ACTIVE` như `seed/metro-line2-seed.sql`. Chạy lại `stations` khi backend chạy để lấy đúng trạng thái trong DB thật.
- Đặc trưng của mô hình dự báo không được dùng mã/tên ga (`forbidden_features`); cờ `operating` thì dùng được, vì ga chưa khai thác không có khách metro.

## Lưu ý về tọa độ ga

- Nguồn từng ga và độ lệch so với tọa độ seed nằm trong `configs/station_coords.csv`. Tọa độ `nominatim` là của địa danh trùng tên (chợ, công viên, giao lộ, đoạn đường), **không phải** vị trí nhà ga trong hồ sơ dự án.
- OSM có 15 ga đang xây/quy hoạch không thuộc 8 tuyến trong DB, chủ yếu là tuyến Thủ Thiêm – Long Thành và các ga ở Đồng Nai. Sơ đồ quy hoạch trong DB chưa có các tuyến này.
- Tọa độ seed của tuyến 2 (ST015–ST024) lệch 100–1.450 m so với Wikidata. Riêng ga Tân Bình (ST022) lệch 3,3 km và thứ tự ga khác với Wikidata (Bà Quẹo – Phạm Văn Bạch – Tân Bình – Tham Lương). Tuyến 2 đang `ACTIVE` nên lệnh `coords` không tự sửa; cần người duyệt rồi sửa trên trang admin hoặc ghi vào `station_coords_manual.csv`.
- Độ phủ D7a trong 2 km (lệnh `check`, 25/12): ga Hiệp Phước không có đoạn đường nào; Tân Kiên, Phước Kiển, Bến xe Cần Giuộc mới, Bình Hưng có dưới 50 đoạn. Đánh giá T2 chỉ có ý nghĩa ở các ga đủ dữ liệu.

## Lưu ý về D7a

- Nhãn LOS đủ 6 mức A–F (20/12): A=13.278, B=4.700, C=3.839, D=3.707, E=3.828, F=4.089.

- `train.csv` có sẵn tọa độ hai đầu đoạn đường, không cần ghép thêm bảng.
- `max_velocity` bị trống ở nhiều dòng mẫu đã xem.
- `date` và `period` trong `train.csv` là giờ **UTC**; `src/forecast/dataset.py` đổi sang giờ Việt Nam (+7), ví dụ `2020-08-02`, `period_23_30` là 06:30 ngày 03/08/2020.
- LOS suy từ tốc độ tuyệt đối (km/h), không phải tỷ lệ so với lúc đường trống, nên hẻm nhỏ dễ bị xếp mức xấu dù không kẹt.
- Dữ liệu thuộc giai đoạn 2020–2021, có thể chịu ảnh hưởng của COVID-19 và chưa có metro.
- Không rõ tốc độ được thu thập bằng cách nào; cần đọc tài liệu của nhóm tác giả.
