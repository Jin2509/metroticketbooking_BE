# Datasheet: chatbot

| Mã | Thư mục | Nguồn | Giấy phép | Cách lấy | Trạng thái |
|---|---|---|---|---|---|
| D0 | `processed/d0_knowledge` | FAQ trong migration V25 | Nội bộ | `python -m prep drafts`, rồi người duyệt | 25/12/2026: 9/50 mục, **tất cả còn DRAFT**, chưa có nguồn chính thức |
| D1 | `processed/d1_intent_slot` | Agent soạn theo mẫu câu và tên ga D3 | Nội bộ | `python -m prep drafts` | 25/12/2026: 720 câu, chưa có người đọc lại |
| D2 | `processed/d2_retrieval` | – | – | – | Chưa làm: chờ D0 được duyệt |
| D5 | `processed/d5_out_of_scope` | Agent soạn | Nội bộ | `python -m prep drafts` | 25/12/2026: 210 câu (105 ngoài phạm vi, 105 tấn công), chưa có người đọc lại |
| D3 | `processed/d3_gazetteer` | Bản chụp sơ đồ quy hoạch của `ml_overcrowded_station` (`configs/stations.csv`, `configs/lines.csv`) | Dữ liệu nội bộ | `python -m prep gazetteer` | 20/12/2026: 64 ga, 8 tuyến (2 đang khai thác), 620 cách gọi |
| D8 | `../eval/golden/golden_D8.jsonl` | Tự soạn | Nội bộ | Tay, chỉ do người soạn | 0/300. Xem `chatbot.md` mục 6 |
| Lookup D3 | `../eval/golden/lookup_D3.jsonl` | Tự soạn | Nội bộ | Tay | 20/12/2026: 38 ca, chạy trong `ChatbotLookupGoldenTest` |

## Lưu ý về D1 và D5

Câu do agent sinh theo mẫu, có thêm biến thể không dấu, viết tắt và lỗi gõ; không phải câu của khách thật. Bộ định tuyến đã được chỉnh trên chính các câu này, nên điểm ở đây không thay cho D8.

## Lưu ý về D3

- Tuyến 2 đang ghi `ACTIVE` theo `seed/metro-line2-seed.sql`, trong khi V33 ghi `UNDER_CONSTRUCTION`, dự kiến 2030. Vì vậy khung offline vẫn báo giá vé cho ga tuyến 2. Cần xác nhận trạng thái trong DB thật rồi chạy lại `python -m crawl stations` và `python -m prep gazetteer`.
- Mỗi mục ghi rõ ga/tuyến đã khai thác hay chưa (`operating`), để chatbot trả lời đúng "tuyến 3A chưa khai thác" thay vì không hiểu câu hỏi.
- Tọa độ trong D3 lấy theo bản chụp từ DB (chưa áp tọa độ đối chiếu của lệnh `coords`). Khi đề xuất `ml_overcrowded_station/proposals/planned_station_coordinates.sql` được duyệt và áp dụng, chạy lại `python -m crawl stations` thì hai bên sẽ khớp.
