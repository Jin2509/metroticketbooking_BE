# Kết quả train M1, M2 (25/12/2026)

**Kết luận: `M1_BASELINE`, `M2_EXPERIMENTAL`. Chưa đề xuất đưa mô hình vào backend.**

M1 tốt hơn mốc trung vị nhưng trượt 2 trong 3 tiêu chí của nó. Bản chạy hằng ngày vì vậy dùng mốc trung vị, ghi `basis = BASELINE` và độ tin cậy `LOW`. Không hạ ngưỡng để đạt.

Mô hình `m1-20261225-a9cdff6`; số gốc trong `m1-20261225-a9cdff6.json`. Dữ liệu D7a: 33.441 quan sát, 03/07/2020–22/04/2021. Tiêu chí: `docs/specs/spec-a-du-bao-quanh-ga.md` mục 7.

## Tiêu chí

| Mã | Chỉ số | Ngưỡng | Đo được | Đạt |
|---|---|---|---|---|
| C1 | Macro-F1 M1 trừ mốc trung vị, T1 | KTC 95% trên 0 | +0,040 [0,019; 0,065], 4.290 dòng, 31 ngày | Có |
| C1 | Như trên, T2 | KTC 95% trên 0 | +0,070 [0,022; 0,090], 7 cụm ga, 120 ngày | Có |
| C2 | Recall gộp CONGESTED + JAMMED, T2 | ≥ 0,70 | 0,657 (precision 0,541) | **Không** |
| C3 | ECE, T1 | ≤ 0,08 | 0,202 | **Không** |
| C4 | Macro-F1 M2 trừ mốc, T1 | KTC 95% trên 0 | +0,203 [0,119; 0,299], 297 ô, 20 ngày | Có |
| C4 | Như trên, T2 | KTC 95% trên 0 | +0,071 [0,004; 0,142], 5 cụm, 62 ngày | Có, sát 0 |
| C5 | Ga có đủ dự báo sau một lần chạy | 64/64 | 64/64, 30.464 dòng, 18,6 giây | Có |

T1: train ở giai đoạn trước, test ở giai đoạn sau. T2: test trên cụm ga mô hình chưa thấy.

## Giá trị tuyệt đối

Thắng mốc chưa có nghĩa là dự báo tốt: mốc cũng yếu.

| Phép thử | Macro-F1 mô hình | Macro-F1 mốc | Recall mô hình | Recall mốc |
|---|---|---|---|---|
| M1, T1 | 0,263 | 0,222 | 0,681 | 0,353 |
| M1, T2 | 0,338 | 0,268 | 0,657 | 0,470 |
| M2, T1 | 0,371 | 0,168 | – | – |
| M2, T2 | 0,397 | 0,326 | – | – |

M1 theo từng cụm ga của T2 (số ga trong `configs/folds.yaml`):

| Cụm | Dòng | Macro-F1 mô hình | Macro-F1 mốc | Recall mô hình | Recall mốc |
|---|---|---|---|---|---|
| 1 | 12.646 | 0,308 | **0,325** | 0,856 | 0,405 |
| 2 | 1.024 | 0,238 | 0,169 | 0,370 | 0,508 |
| 3 | 597 | 0,440 | 0,151 | 0,828 | 0,983 |
| 4 | 1.887 | 0,305 | **0,410** | 0,285 | 0,415 |
| 5 | 2.488 | 0,324 | 0,284 | 0,567 | 0,484 |
| 6 | 16.191 | 0,335 | 0,211 | 0,807 | 0,127 |
| 7 | 7.914 | 0,416 | 0,324 | 0,886 | 0,371 |

## Vì sao trượt

- **C2:** recall trung bình bị kéo xuống bởi cụm 2 (Thủ Đức – Suối Tiên) và cụm 4 (Thạnh Xuân, Gò Vấp), nơi ít dữ liệu. Các cụm trung tâm đạt trên 0,8.
- **C3:** ở T1 mô hình chỉ đưa ra hai mức thoáng và kẹt nặng, không bao giờ chọn hai mức giữa, và xác suất lệch xa thực tế. Đã hiệu chỉnh nhiệt độ trên tập validation nhưng không đủ; có thể do giao thông giai đoạn test khác giai đoạn train.
- Đặc trưng thời gian chiếm phần lớn độ quan trọng (`slot_sin` 0,31; `weekday_cos` 0,13), đặc trưng vị trí cao nhất chỉ 0,08 (`school_2km`).
- Đã thử 6 cấu hình trên validation, chọn tham số mặc định. **Không chỉnh tiếp**, vì đã xem kết quả test: chỉnh nữa thì số trên không còn khách quan.
- M2 ở T2 bỏ cụm 2 (28 ô) và cụm 3 (10 ô) vì dưới 30 ô; ở cụm 6 mô hình thua mốc (0,273 so với 0,371).

## Giới hạn

- D7a là dữ liệu 2020–2021, có COVID-19, trước khi metro chạy. Chưa kiểm chứng với giao thông hiện nay.
- Không có D7b (TomTom) nên các ngày chỉ khác nhau theo thứ và thời tiết.
- Không dự báo được 23:00–05:59; ngày lễ và Tết luôn ở mức `LOW`.
- Tọa độ của phần lớn ga quy hoạch là gần đúng. Năm ga gần như không có dữ liệu trong 2 km (dưới 50 đoạn đường): Tân Kiên, Phước Kiển, Hiệp Phước, Bến xe Cần Giuộc mới, Bình Hưng.
- Train dùng thời tiết đã xảy ra, chạy thật dùng thời tiết dự báo, nên sai số thật cao hơn số ở đây.
- Nguồn: © OpenStreetMap contributors (ODbL), Open-Meteo (CC BY 4.0), nhóm nghiên cứu ĐH Bách Khoa TP.HCM (D7a). Cần kiểm tra điều khoản API miễn phí của Open-Meteo trước khi dùng cho sản phẩm thương mại.

## Nhóm cần quyết định

1. Có thu thập dữ liệu mới (TomTom, D7b) không? Đây là cách chính để cải thiện C2, C3, nhưng phải có người xác nhận điều khoản cho phép lưu và train trước.
2. Trong lúc chờ: chưa hiển thị dự báo cho khách, hay hiển thị mốc trung vị kèm nhãn "ước lượng, độ tin cậy thấp"?

## Chạy lại

```bash
.venv/bin/python -m train.train_traffic --split all     # khoảng 40 giây, ghi báo cáo JSON và models/
.venv/bin/python -m src.forecast.run_daily              # dự báo 7 ngày, ghi data/forecasts/<ngày>/
```

Chạy hai lần trên cùng dữ liệu cho cùng kết quả.
