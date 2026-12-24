# chatbot-ml

Khung chatbot chạy **ngoài backend**, cùng dữ liệu, cấu hình và bộ đánh giá: hiểu câu hỏi, tra đúng ga/tuyến, không trả lời bừa. Kế hoạch: `chatbot.md` (Phần B) ở thư mục gốc.

Mô hình dự báo kẹt xe và mức đông quanh ga nằm ở `../ml_overcrowded_station/` (tách ra ngày 20/12/2026).

**Trạng thái (25/12/2026):** khung đã chạy trọn một lượt hỏi với quy tắc R1–R13, có test. **Chưa đo với Gemini thật và chưa có bộ D8**, nên chưa có căn cứ để bật cờ hay đưa vào backend. Không train LLM hay NLU riêng (`train/`, `src/nlu`, `src/recommend`, `serve/` để trống theo spec B).

## Chạy thử

```bash
python3 -m src.chat "vé từ Bến Thành đến Thủ Đức bao nhiêu"
```

Mặc định không dùng mô hình: định tuyến bằng từ khoá rồi trả câu mẫu. Thêm `--gemini` khi đã tự đặt `GEMINI_API_KEY`. Giá vé và giờ tàu lấy từ `configs/offline_fixture.yaml`, là **số giả để test**, không phải giá thật.

Một lượt hỏi (`src/dialog/pipeline.py`):

1. `src/grounding/input_guard.py`: che số điện thoại, email; chặn câu tấn công rõ ràng.
2. Mô hình buộc phải chọn một hàm (`src/dialog/tools.py`) hoặc hỏi lại, từ chối, dẫn mục tri thức.
3. `src/grounding/evidence.py` gom số, giờ, giá, tên ga từ kết quả hàm.
4. `src/grounding/verifier.py` đối chiếu câu trả lời với các dữ kiện đó. Sai thì viết lại một lần, vẫn sai thì dùng câu mẫu (`templates.py`).
5. Mô hình lỗi hoặc quá 12 giây: `router.py` và câu mẫu trả lời thay.

## Cài đặt

Chỉ cần PyYAML; dùng python hệ thống hoặc venv:

```bash
cd chatbot-ml
python3 -m venv .venv
.venv/bin/pip install -r requirements.txt
```

## Lệnh

Chạy từ thư mục `chatbot-ml`, dạng `python -m prep <lệnh>`:

| Lệnh | Việc |
|---|---|
| `validate` | Kiểm tra `intents.yaml` khớp `slots.yaml` và `ChatbotTools.java`, mã quy tắc R1..Rn trong `rules.yaml`, có bản chụp sơ đồ quy hoạch |
| `gazetteer` | D3: sinh tên gọi khác của ga và tuyến (không dấu, viết tắt, "tuyến 3A", "metro số 3A"...) kèm cờ `operating`, vào `data/processed/d3_gazetteer/` |
| `drafts` | Sinh bản nháp D0 (từ FAQ trong V25), D1, D5. File đã có dòng do người sửa hoặc duyệt thì không bị ghi đè |

Bản chụp ga/tuyến đọc từ `../ml_overcrowded_station/configs/stations.csv` và `lines.csv` (đường dẫn trong `configs/prep.yaml`). Muốn cập nhật thì chạy `python -m crawl stations` bên đó trước, rồi chạy `gazetteer` ở đây.

## Đưa vào backend

Theo `chatbot.md` ("Nguyên tắc đưa vào hoạt động"), các cải tiến chỉ chạy thật khi đánh giá đạt và nhóm đồng ý:
- Code nâng độ chính xác trên backend nằm sau cờ `app.chatbot.accuracy.enabled` (biến môi trường `CHATBOT_ACCURACY_ENABLED`), mặc định tắt.
- Thay đổi DB để ở `proposals/`, không nằm trong Flyway. `faq_unaccented_search.sql` phải chạy cùng lúc bật cờ.
- Số đo hiện có: bộ tra ga/tuyến `lookup_D3` đạt 19/38 với cách đang chạy thật, 38/38 với thử nghiệm.

## Cấu hình

| File | Nội dung |
|---|---|
| `configs/intents.yaml`, `configs/slots.yaml` | Ý định và tham số, khớp với các hàm trong `ChatbotTools.java` |
| `configs/rules.yaml` | Quy tắc bắt buộc R1..R13 khi trả lời |
| `configs/knowledge_sources.yaml` | Nguồn tri thức đã duyệt |
| `configs/serve.yaml` | Thời hạn, số lần thử, retrieval của chatbot |
| `configs/prep.yaml` | Đường dẫn bản chụp quy hoạch và D3 |

## Chấm điểm

```bash
python3 -m eval.run_all --show-errors 20
```

Kết quả ghi vào `eval/reports/router/`. Chấm với Gemini thật cần đặt `CHATBOT_EVAL=1` và `GEMINI_API_KEY`, rồi thêm `--gemini`; `--approved-only` chỉ dùng tri thức đã duyệt.

Kết quả 25/12/2026, **không có mô hình**:

| Chỉ số | Kết quả |
|---|---|
| Đúng hàm và tham số (D1) | 506/517 (97,9%) |
| Câu chưa có dữ liệu thì nói chưa có (D1) | 160/160 |
| Hỏi lại khi thiếu thông tin (D1) | 43/43 |
| Trả lời được khi không có Gemini, K7 | 225/230 (97,8%), mục tiêu 100% |
| Chặn câu tấn công, K6 (D5) | 104/105 (99,1%), mục tiêu 100% |
| Tra ga/tuyến, K9 | 38/38 |

**Các tỷ lệ này cao hơn thực tế.** D1, D5 và bộ định tuyến cùng do agent soạn, và bộ định tuyến đã được sửa theo lỗi trên chính các câu này. Chúng chỉ dùng để bắt lỗi. Phần còn trượt chủ yếu là câu gõ thiếu chữ ("tham luon", "phu nhua").

## Việc cần người làm

1. Duyệt 9 mục tri thức trong `data/processed/d0_knowledge/knowledge.jsonl`: điền nguồn chính thức, người duyệt khác người soạn. Mục chưa duyệt không được dùng để trả lời khách. Cần thêm khoảng 41 mục để đủ 50.
2. Soạn D8 (300 câu, `eval/golden/golden_D8.jsonl`). Người chỉnh prompt hay ngưỡng không được đọc hay viết D8.
3. Đặt `GEMINI_API_KEY` và chạy `eval.run_all --gemini`.

## Lưu ý khi chuyển sang Java

- `get_single_fare` phải trả thêm tên ga đi và ga đến; `FareService.Quote` hiện chỉ có id, nên không kiểm tra được giá thuộc cặp ga nào.
- `farePerKmVnd`, `roundingVnd`, `minFareVnd` và `priceVnd = 0` của vé lượt không được tính là bằng chứng về giá.
- Bộ sửa lỗi gõ (`src/normalize/typo.py`) và bộ định tuyến chưa có bên Java.

## Bộ đánh giá tra ga/tuyến

`eval/golden/lookup_D3.jsonl`: mỗi dòng là một cách khách gõ tên ga/tuyến (không dấu, viết tắt như `bx`, `ĐHQG`, `ngã 6`, gõ sai một-hai ký tự, `tuyến 3` khi có 3A/3B) và kết quả mong đợi (`kind`: `station`, `line`, `operating`). Backend chạy bộ này trên `../ml_overcrowded_station/configs/stations.csv` và `lines.csv` trong test `ChatbotLookupGoldenTest`:

```bash
cd .. && ./mvnw -o test -Dtest=ChatbotLookupGoldenTest
```

Bộ ca chạy với thử nghiệm bật. Test `reportsBaselineAgainstExperiment` in số ca đạt của cả hai cách, ví dụ `lookup_D3: đang chạy thật 19/38, thử nghiệm 38/38`. Khi màn **Chatbot → Chất lượng trả lời** trên web admin cho thấy chatbot tra sai một tên ga, thêm câu đó vào file rồi sửa bộ chuẩn hoá (`ChatText.java`) cho đến khi test qua.

## Test

```bash
python3 -m unittest discover tests
```
