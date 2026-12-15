-- MetroTicket: seed tuyến Metro số 2 (Bến Thành - Tham Lương, giai đoạn 1) để thử các chức năng trên tuyến mới.
-- Idempotent: chạy lại nhiều lần không tạo trùng. Không xoá dữ liệu có sẵn.
-- Tiền đề: đã có tuyến BTS-01 và ga ST001 (Bến Thành), bảng/giá vé từ các migration V10-V31.
-- Số liệu mô phỏng: toạ độ ga xấp xỉ, quãng đường co giãn để tổng ~11,3 km, tàu chạy 60 km/h như tuyến 1.
-- Tuyến để ACTIVE (dự án thực tế đang thi công) để tìm đường, vé lượt, soát vé, bãi xe... áp dụng được.
-- Muốn ẩn khỏi người dùng thì: UPDATE metro_line SET status = 'UNDER_CONSTRUCTION' WHERE code = 'BTS-02';

BEGIN;

INSERT INTO metro_line (code, name_line, color_hex, description, status, created_at, updated_at)
VALUES ('BTS-02', 'Bến Thành - Tham Lương', '#E4002B',
        'Tuyến Metro số 2 giai đoạn 1 Bến Thành - Tham Lương, khoảng 11,3 km với 11 nhà ga (số liệu mô phỏng).',
        'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
ON CONFLICT (code) DO UPDATE
SET name_line = EXCLUDED.name_line, color_hex = EXCLUDED.color_hex, description = EXCLUDED.description,
    status = EXCLUDED.status, updated_at = CURRENT_TIMESTAMP;

-- 10 ga mới; Bến Thành (ST001) dùng chung với tuyến 1 nên là ga đổi tuyến.
INSERT INTO station (code, name_station, latitude, longitude, address, district, image_url,
                     is_interchange, status, created_at, updated_at)
VALUES
    ('ST015', 'Tao Đàn', 10.7742000, 106.6925000, NULL, 'Quận 1', NULL, FALSE, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
    ('ST016', 'Dân Chủ', 10.7760000, 106.6830000, NULL, 'Quận 3', NULL, FALSE, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
    ('ST017', 'Hòa Hưng', 10.7794000, 106.6722000, NULL, 'Quận 10', NULL, FALSE, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
    ('ST018', 'Lê Thị Riêng', 10.7838000, 106.6668000, NULL, 'Quận 10', NULL, FALSE, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
    ('ST019', 'Phạm Văn Hai', 10.7905000, 106.6590000, NULL, 'Tân Bình', NULL, FALSE, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
    ('ST020', 'Bảy Hiền', 10.7935000, 106.6527000, NULL, 'Tân Bình', NULL, FALSE, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
    ('ST021', 'Nguyễn Hồng Đào', 10.7945000, 106.6440000, NULL, 'Tân Bình', NULL, FALSE, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
    ('ST022', 'Tân Bình', 10.8005000, 106.6370000, NULL, 'Tân Bình', NULL, FALSE, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
    ('ST023', 'Bà Queo', 10.8130000, 106.6230000, NULL, 'Tân Phú', NULL, FALSE, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
    ('ST024', 'Tham Lương', 10.8330000, 106.6150000, NULL, 'Quận 12', NULL, FALSE, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
ON CONFLICT (code) DO UPDATE
SET name_station = EXCLUDED.name_station, latitude = EXCLUDED.latitude, longitude = EXCLUDED.longitude,
    district = EXCLUDED.district, status = EXCLUDED.status, updated_at = CURRENT_TIMESTAMP;

UPDATE station SET is_interchange = TRUE, updated_at = CURRENT_TIMESTAMP WHERE code = 'ST001';

-- Thứ tự ga, quãng đường và thời gian chạy giữa hai ga liên tiếp.
DELETE FROM line_station WHERE line_id = (SELECT id FROM metro_line WHERE code = 'BTS-02');
INSERT INTO line_station (line_id, station_id, station_order, distance_from_prev_km,
                          travel_time_from_prev_seconds, dwell_time_seconds, created_at)
SELECT ml.id, s.id, route.station_order, route.distance_km, route.travel_seconds, 30, CURRENT_TIMESTAMP
FROM metro_line ml
CROSS JOIN (VALUES
    (1, 'ST001', 0.000, 0),
    (2, 'ST015', 0.635, 38),
    (3, 'ST016', 0.990, 59),
    (4, 'ST017', 1.160, 70),
    (5, 'ST018', 0.718, 43),
    (6, 'ST019', 1.060, 64),
    (7, 'ST020', 0.716, 43),
    (8, 'ST021', 0.896, 54),
    (9, 'ST022', 0.950, 57),
    (10, 'ST023', 1.936, 116),
    (11, 'ST024', 2.238, 134)
) AS route(station_order, station_code, distance_km, travel_seconds)
JOIN station s ON s.code = route.station_code
WHERE ml.code = 'BTS-02';

-- Chuyển tuyến tại Bến Thành, cả hai chiều (tìm đường chỉ đổi tuyến khi có bản ghi đúng chiều).
INSERT INTO line_transfer (station_id, from_line_id, to_line_id, transfer_time_minutes, status)
SELECT s.id, a.id, b.id, 5, 'ACTIVE'
FROM station s, metro_line a, metro_line b
WHERE s.code = 'ST001'
  AND ((a.code = 'BTS-01' AND b.code = 'BTS-02') OR (a.code = 'BTS-02' AND b.code = 'BTS-01'))
  AND NOT EXISTS (SELECT 1 FROM line_transfer x
                  WHERE x.station_id = s.id AND x.from_line_id = a.id AND x.to_line_id = b.id);

-- Đoàn tàu: 6 tàu sẵn sàng/đang chạy + 1 tàu bảo trì.
INSERT INTO train (code, name_train, line_id, capacity, manufacture_year, status, created_at, updated_at)
SELECT seed.code, seed.name_train, ml.id, 400, 2025, seed.status, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
FROM metro_line ml
CROSS JOIN (VALUES
    ('TR-101', 'Metro 2-01', 'IN_OPERATION'),
    ('TR-102', 'Metro 2-02', 'IN_OPERATION'),
    ('TR-103', 'Metro 2-03', 'READY'),
    ('TR-104', 'Metro 2-04', 'READY'),
    ('TR-105', 'Metro 2-05', 'READY'),
    ('TR-106', 'Metro 2-06', 'READY'),
    ('TR-107', 'Metro 2-07', 'MAINTENANCE')
) AS seed(code, name_train, status)
WHERE ml.code = 'BTS-02'
ON CONFLICT (code) DO UPDATE
SET name_train = EXCLUDED.name_train, line_id = EXCLUDED.line_id, status = EXCLUDED.status,
    updated_at = CURRENT_TIMESTAMP;

-- Cấu hình vận hành ACTIVE: 6 tàu x 7 phút = 2 x (17 chạy + 4 quay đầu) = 42; 17 phút >= 678 s chạy + 270 s dừng.
INSERT INTO operation_config (line_id, version, number_of_trains, headway_minutes, running_time_minutes,
                              turnaround_time_minutes, start_time, end_time, effective_from, effective_to,
                              status, created_by, submitted_at, approved_by, approved_at, rejection_reason,
                              created_at, updated_at)
SELECT ml.id, COALESCE((SELECT MAX(o.version) + 1 FROM operation_config o WHERE o.line_id = ml.id), 1),
       6, 7, 17, 4, TIME '05:00:00', TIME '22:00:00', TIMESTAMPTZ '2025-01-01 00:00:00+07', NULL,
       'ACTIVE', adm.id, CURRENT_TIMESTAMP, adm.id, CURRENT_TIMESTAMP, NULL, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
FROM metro_line ml
LEFT JOIN LATERAL (SELECT u.id FROM app_user u JOIN user_role ur ON ur.user_id = u.id
                   JOIN role r ON r.id = ur.role_id AND r.code = 'ADMIN'
                   WHERE u.status = 'ACTIVE' ORDER BY u.created_at LIMIT 1) adm ON TRUE
WHERE ml.code = 'BTS-02'
  AND NOT EXISTS (SELECT 1 FROM operation_config c WHERE c.line_id = ml.id AND c.status = 'ACTIVE');

-- Bãi xe tại 3 ga (Park & Ride) và bảng giá theo loại xe.
INSERT INTO parking_lot (station_id, code, name, address, open_time, close_time, status)
SELECT s.id, v.code, v.name, NULL, TIME '05:00', TIME '23:00', 'ACTIVE'
FROM (VALUES
    ('PK-ST020', 'ST020', 'Bãi xe ga Bảy Hiền'),
    ('PK-ST023', 'ST023', 'Bãi xe ga Bà Queo'),
    ('PK-ST024', 'ST024', 'Bãi xe ga Tham Lương')
) AS v(code, station_code, name)
JOIN station s ON s.code = v.station_code
ON CONFLICT (code) DO NOTHING;

INSERT INTO parking_rate (lot_id, vehicle_type, capacity, day_price_vnd, overnight_price_vnd,
                          monthly_price_vnd, park_and_ride_discount_percent)
SELECT pl.id, v.vehicle_type, v.capacity, v.day_price, v.overnight_price, v.monthly_price, v.discount
FROM parking_lot pl
CROSS JOIN (VALUES
    ('BICYCLE',   100,  2000,  3000,   50000, 100),
    ('MOTORBIKE', 300,  5000, 10000,  120000,  50),
    ('CAR',        20, 25000, 50000, 1200000,   0)
) AS v(vehicle_type, capacity, day_price, overnight_price, monthly_price, discount)
WHERE pl.code IN ('PK-ST020', 'PK-ST023', 'PK-ST024')
ON CONFLICT (lot_id, vehicle_type) DO NOTHING;

-- Nhân viên demo (nếu đã seed) được phân công thêm ga Bảy Hiền và Tham Lương để thử soát vé tuyến mới.
INSERT INTO staff_station (user_id, station_id, status)
SELECT u.id, s.id, 'ACTIVE'
FROM app_user u
JOIN station s ON s.code IN ('ST020', 'ST024')
WHERE lower(u.email) = 'staff.demo@metroticket.test'
  AND NOT EXISTS (SELECT 1 FROM staff_station x
                  WHERE x.user_id = u.id AND x.station_id = s.id AND x.status = 'ACTIVE');

-- Thông báo đã duyệt cho tuyến mới.
INSERT INTO announcement (line_id, station_id, title, content, severity, starts_at, ends_at, status, scope,
                          created_by, submitted_at, approved_by, approved_at)
SELECT ml.id, NULL, 'Khai thác thử tuyến Metro số 2',
       'Tuyến Bến Thành - Tham Lương mở thử nghiệm, đổi tuyến với tuyến số 1 tại ga Bến Thành.',
       'INFO', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL '60 days', 'APPROVED', 'LINE',
       NULL, CURRENT_TIMESTAMP, NULL, CURRENT_TIMESTAMP
FROM metro_line ml
WHERE ml.code = 'BTS-02'
  AND NOT EXISTS (SELECT 1 FROM announcement a WHERE a.line_id = ml.id AND a.title = 'Khai thác thử tuyến Metro số 2');

COMMIT;
