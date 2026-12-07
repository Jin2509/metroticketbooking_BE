# Báo cáo thực hiện checklist kiểm thử — Ngọc Tài

**Ngày cập nhật:** 07/12/2026
**Phạm vi:** Backend, Web và Mobile
**Nhánh làm việc:** `test-audit/ngoc-tai-2026-12-07` trên cả ba repo
**Trạng thái phát hành:** Đã commit riêng từng repo; chưa push.

## Tóm tắt

Đã triển khai các hạng mục API forecast, xử lý cấu hình lưu ảnh, CI, coverage, kiểm tra API contract, E2E phân quyền trên Web và một số sửa lỗi/test trên Mobile. Web E2E, typecheck, lint và Mobile analyzer đã chạy đạt trong các lượt kiểm tra đã thực hiện.

Checklist chưa hoàn tất hoàn toàn: accessibility sweep và full test suite của Mobile còn lỗi; các test backend phụ thuộc Docker/Testcontainers chưa được xác nhận chạy tại máy. Phần golden phụ thuộc CRIT-01 của Tấn chưa làm. Không sửa hoặc nhận các phần việc Tấn được giao.

## Thay đổi theo repo

### Backend — `metroticketbooking_BE`

- Thêm hai endpoint forecast dưới `/api/v1` cùng controller, DTO và service; phía Mobile được cập nhật đường dẫn tương ứng.
- Bổ sung kiểm thử hồi quy cho forecast, HTTP/security và trường hợp storage ảnh chưa được cấu hình.
- Cập nhật `.env.example` và `docker-compose.yml` cho cấu hình S3/MinIO.
- Thêm JaCoCo và workflow CI gồm build/verify, PostgreSQL với pgvector, Redis, Mailpit, MinIO và API flow.
- Sửa `scripts/api_contract_check.py` để tránh nhận nhầm base path và chuỗi nội suy.

**Kiểm tra đã thực hiện**

- `./mvnw -DskipTests package`: pass, bao gồm compile test sources.
- Test cho trường hợp storage chưa cấu hình: pass.
- `scripts/api_contract_check.py`: không còn báo thiếu endpoint mà client gọi; vẫn có một số endpoint backend không được client sử dụng.
- Chưa xác nhận toàn bộ test HTTP/Testcontainers hoặc API flow chạy tại máy vì môi trường không có Docker. Cần CI xác nhận.
- JaCoCo report đã được tạo nhưng có cảnh báo class mismatch do execution data cũ; không dùng kết quả đó làm coverage chuẩn.

### Web — `metrovn_fe`

- Thêm workflow CI chạy typecheck, lint và test.
- Thêm cấu hình Vitest coverage bằng V8.
- Thêm Playwright E2E kiểm tra ma trận quyền ADMIN/MANAGER/ACCOUNTANT trên các route quản trị.
- Chỉnh cấu hình Prettier và test chatbot để kết quả ngày tháng ổn định.

**Kiểm tra đã thực hiện**

- Playwright E2E: **15/15 pass**.
- `pnpm typecheck`: pass.
- `pnpm lint`: pass, còn 9 cảnh báo Fast Refresh đã có.
- `pnpm test:coverage`: **190 tests pass**; statement coverage **29.72%**.
- E2E dùng session role mock trong `localStorage` để kiểm tra route guard; không xác nhận luồng đăng nhập thực tế.

### Mobile — `metrobookingticket_mobile`

- Sửa endpoint forecast và thêm coverage test cho contract phía Mobile.
- Sửa `getCatalog(refresh: true)` để refresh bỏ qua cache; bổ sung test hồi quy.
- Tắt Riverpod retry trong test splash.
- Sửa các lỗi analyzer info, cập nhật Makefile/README và thêm workflow CI với `flutter analyze`, `flutter test` và coverage.
- Điều chỉnh một số màu và nhãn để cải thiện tương phản; cập nhật màu chữ của bottom navigation và foreground của lựa chọn chế độ soát vé.

**Kiểm tra đã thực hiện**

- `flutter analyze`: pass, không còn issue.
- Test `network_usecases_test.dart` với coverage: **4 tests pass**.
- Test tương phản đăng ký (`/auth/register`): pass sau cập nhật màu nhãn.
- Accessibility sweep vẫn fail ở một số route, gồm `/p/home` và `/s/scan`; bottom navigation và một số màu chữ vẫn chưa đạt tỉ lệ WCAG 4.5:1.
- Trong các lượt chạy sweep, còn lỗi `No Overlay widget found` tại `MascotRunIntro` sau đăng nhập, thuộc vấn đề Overlay/CRIT-01 đang chờ xử lý.
- Full suite trước đó: **165 pass, 181 fail**; lỗi liên quan Overlay và golden chưa được xử lý trong phạm vi này.
- Chưa cập nhật 24 golden: chờ Tấn hoàn tất CRIT-01 rồi mới tạo và review diff.

## Commit

| Repo | Commit | Nội dung |
|---|---|---|
| Backend | `54b4443` | `test: cover backend API and CI gaps` |
| Web | `5710f11` | `test: add web CI and authorization E2E` |
| Mobile | `ddcc32a` | `test: cover mobile API and accessibility gaps` |

Các thay đổi pre-existing/ngoài phạm vi không được đưa vào commit, gồm `src/routeTree.gen.ts` của Web, `android/gradle.properties`, `.settings/`, crash/replay logs và test output của Mobile. Các commit vẫn chỉ ở local; chưa push.

## Việc còn lại

1. Xử lý Overlay/CRIT-01 trước khi chạy lại full Mobile suite và cập nhật golden.
2. Sửa các tương phản còn vi phạm WCAG, rồi chạy lại accessibility sweep toàn bộ route.
3. Chạy backend Testcontainers/API flow trong môi trường có Docker hoặc xác nhận qua CI; làm mới JaCoCo execution data trước khi đánh giá coverage.
4. Sau khi các lỗi phụ thuộc được xử lý, chạy lại full Mobile suite và các workflow CI trên PR.
5. Chỉ push sau khi có xác nhận của người dùng.
