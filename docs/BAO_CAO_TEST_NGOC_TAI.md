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

## Rà soát bổ sung các luồng vận hành (08/12/2026)

Rà soát tĩnh thêm các luồng bản đồ/vận hành, thông báo, chatbot và thanh toán Mobile. Không sửa mã nguồn, không chạy kiểm thử runtime trong lượt rà soát này; các phát hiện dưới đây cần được xác nhận lại bằng kiểm thử tích hợp trước khi phát hành.

1. **Chatbot có nguy cơ hiển thị giờ tàu theo UTC thay vì giờ Việt Nam.** Tool `get_next_trains` lấy `generatedAt` và `expectedDepartureAt` từ `Instant.toString()` (UTC, hậu tố `Z`), nhưng DTO kết quả không có trường múi giờ. Trong khi đó mô phỏng backend tính giờ vận hành theo `Asia/Ho_Chi_Minh`. Nếu chatbot nêu trực tiếp giờ từ timestamp UTC, giờ có thể lệch 7 tiếng. Liên quan: `src/main/java/com/metroticket_api/metro/train/TrainPositionService.java`, `src/main/java/com/metroticket_api/chatbot/ChatbotTools.java`.

2. **Web chưa nhận vị trí tàu qua WebSocket.** Backend đã đăng ký `/ws/lines/{lineCode}/train-positions`, nhưng Web không có client kết nối; bản đồ hiện lấy vị trí từ mô phỏng frontend. Mô phỏng này tạo chuyến theo headway mà không dùng số tàu khai báo hoặc thời gian quay đầu, nên số lượng/vị trí hiển thị có thể khác mô phỏng backend và không phải dữ liệu live. Liên quan: `src/main/java/com/metroticket_api/metro/train/TrainPositionWebSocketConfig.java`, `metrovn_fe/src/pages/map/hooks/useMap.ts`, `metrovn_fe/src/lib/train-simulation.ts`.

3. **Hành khách có thể không thấy thông báo vận hành trên bản đồ Web.** `useMap` chỉ bật truy vấn announcement khi người dùng có quyền quản lý hoặc duyệt; người dùng không có các quyền này không tải danh sách, dù backend trả announcement đã duyệt cho người không quản lý. Liên quan: `metrovn_fe/src/pages/map/hooks/useMap.ts`, `src/main/java/com/metroticket_api/metro/announcement/AnnouncementService.java`.

4. **Bản đồ có thể tiếp tục mô phỏng cấu hình vận hành đã hết hạn.** Frontend chỉ lọc cấu hình theo `status === "ACTIVE"` và không kiểm tra `effectiveFrom`/`effectiveTo`. Backend lọc cả khoảng hiệu lực khi lấy cấu hình hiện hành; một cấu hình vẫn mang trạng thái ACTIVE sau khi hết hạn có thể khiến bản đồ tiếp tục hiển thị tàu không còn hoạt động. Liên quan: `metrovn_fe/src/pages/map/hooks/useMap.ts`, `src/main/java/com/metroticket_api/metro/operation/OperationConfigService.java`.

5. **Giờ mô phỏng trên bản đồ phụ thuộc múi giờ của trình duyệt.** Frontend dùng `Date.getHours()` để đối chiếu với giờ chạy tuyến, còn backend chuyển thời điểm sang `Asia/Ho_Chi_Minh`. Máy người dùng đặt múi giờ khác UTC+7 có thể thấy mô phỏng sai giờ. Liên quan: `metrovn_fe/src/lib/train-simulation.ts`, `src/main/java/com/metroticket_api/metro/train/TrainPositionService.java`.

6. **Lỗi truy vấn trạng thái thanh toán Mobile bị che khuất.** Polling bắt mọi lỗi rồi bỏ qua và tiếp tục thử lại định kỳ; nếu lỗi kéo dài, giao diện có thể tiếp tục chờ mà không báo rõ sự cố truy vấn trạng thái. Liên quan: `metrobookingticket_mobile/metro_mobile/lib/features/booking/data/repositories/booking_repository_impl.dart`.

Các phát hiện này là kết quả đọc luồng mã nguồn, chưa được tái hiện bằng môi trường chạy. Chưa có thay đổi code hoặc commit sửa lỗi tương ứng.

### Phát hiện bổ sung: cấu hình, đặt vé và gửi thông báo

7. **Ngày hiệu lực cấu hình vận hành không khớp định dạng API.** Web dùng ô `type="date"` và gửi `YYYY-MM-DD` nguyên trạng; backend nhận `Instant`. Ngoài nguy cơ request bị từ chối do thiếu thời điểm/múi giờ, Web cũng giữ timestamp ISO backend trả về rồi dùng trực tiếp cho ô date và hàm hiển thị ngày chỉ xử lý `YYYY-MM-DD`, dẫn tới ngày sửa/xem cấu hình có thể sai định dạng. Liên quan: `metrovn_fe/src/pages/trains/components/ConfigEditorDialog.tsx`, `metrovn_fe/src/pages/trains/trains.service.ts`, `metrovn_fe/src/lib/operations.queries.ts`, `src/main/java/com/metroticket_api/metro/operation/OperationConfigDtos.java`.

8. **Web và backend đánh giá khả thi cấu hình vận hành khác nhau.** Frontend dùng `ceil(cycle/headway)` và ghi rõ thiếu tàu vẫn lưu nháp được; backend yêu cầu `numberOfTrains × headway = cycle` và gọi kiểm tra khả thi ngay khi tạo/sửa. Ví dụ chu kỳ 74 phút, headway 6 phút, frontend tính cần 13 tàu nhưng backend từ chối vì 13 × 6 không bằng 74. Vì vậy cấu hình được Web cho lưu nháp vẫn có thể bị backend từ chối trước khi gửi duyệt. Liên quan: `metrovn_fe/src/lib/operations.ts`, `metrovn_fe/src/pages/trains/components/ConfigEditorDialog.tsx`, `src/main/java/com/metroticket_api/metro/operation/OperationConfigService.java`.

9. **Màn xác nhận đặt vé Mobile có thể hiển thị giá khác số tiền thực thu.** Preview Mobile luôn trả `discounts: []`; backend có thể tự áp ưu đãi sinh viên nếu người mua đủ điều kiện. Do đó màn xác nhận có thể hiện giá gốc trong khi đơn tạo sau đó có giá đã giảm. Liên quan: `metrobookingticket_mobile/metro_mobile/lib/features/booking/data/dtos/booking_dtos.dart`, `metrobookingticket_mobile/metro_mobile/lib/features/booking/presentation/widgets/booking_confirm/fare_breakdown.dart`, `src/main/java/com/metroticket_api/ticket/TicketService.java`.

10. **Luồng mua vé Mobile chưa cho chọn dùng CPoint/ưu đãi sinh viên.** Request Mobile chỉ chứa loại vé và ga đi/đến, payload mua vé không gửi `studentDiscount` hoặc `pointsToUse`. Backend có hỗ trợ hai trường này; nếu không gửi `studentDiscount`, backend tự áp ưu đãi sinh viên đủ điều kiện, còn điểm dùng mặc định bằng 0. Người dùng không thể chủ động chọn số điểm để trừ hoặc chọn giá thường khi đủ điều kiện sinh viên. Liên quan: `metrobookingticket_mobile/metro_mobile/lib/features/booking/domain/entities/booking_request.dart`, `metrobookingticket_mobile/metro_mobile/lib/features/booking/data/dtos/booking_dtos.dart`, `src/main/java/com/metroticket_api/ticket/TicketDtos.java`, `src/main/java/com/metroticket_api/ticket/TicketService.java`.

11. **Danh sách khuyến mãi Mobile luôn rỗng; chưa có luồng áp khuyến mãi khi đặt vé.** `LoyaltyRemoteSource.getPromotions()` trả danh sách hằng rỗng, còn request đặt vé không có mã khuyến mãi. Backend hiện có loại chiến dịch PROMOTION cho thông báo nhưng không đồng nghĩa với API/mã giảm giá áp dụng vào giá vé. Liên quan: `metrobookingticket_mobile/metro_mobile/lib/features/loyalty/data/sources/loyalty_remote_source.dart`, `metrobookingticket_mobile/metro_mobile/lib/features/booking/domain/entities/booking_request.dart`.

12. **Duyệt thông báo vận hành không gửi email.** Backend tạo campaign từ announcement với push bật và email tắt cố định; form Web cũng không có lựa chọn gửi email. Vì vậy duyệt thông báo vận hành không tạo email delivery, kể cả khi người vận hành mong muốn gửi qua email. Liên quan: `metrovn_fe/src/pages/notifications/components/Composer.tsx`, `src/main/java/com/metroticket_api/metro/announcement/AnnouncementService.java`, `src/main/java/com/metroticket_api/notification/campaign/CampaignService.java`.

Các phát hiện bổ sung trên cũng là rà soát tĩnh, chưa chạy runtime/test tích hợp. Chưa có sửa mã nguồn cho các vấn đề này.

13. **Ô số cấu hình bị ép về `0` khi xóa nội dung.** `ConfigEditorDialog` chuyển mọi giá trị nhập qua `Number(e.target.value)`, nên chuỗi rỗng thành `0` ngay lập tức; người dùng không thể để ô trống để nhập lại. Người dùng cũng ghi nhận thao tác nhập sau khi ô bị reset có thể cho cảm giác thành `012` thay vì `12`. Do đây là input được điều khiển bằng giá trị số, việc `012` còn hiển thị sau lần render cần được xác nhận trên trình duyệt; lỗi chuyển ô trống thành `0` đã rõ từ mã nguồn. Liên quan: `metrovn_fe/src/pages/trains/components/ConfigEditorDialog.tsx`.
