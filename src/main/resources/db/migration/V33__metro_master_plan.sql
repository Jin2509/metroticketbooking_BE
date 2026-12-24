-- ============================================================
-- Sơ đồ tổng quát quy hoạch Metro TP.HCM
-- ============================================================
-- 1. Thêm trạng thái PLANNED (quy hoạch, chưa khởi công). Tuyến mới tạo mặc định ở trạng thái này;
--    admin chuyển sang ACTIVE khi tuyến đưa vào khai thác.
-- 2. Thêm thuộc tính quy hoạch cho metro_line.
-- 3. Seed các tuyến theo quy hoạch (QĐ 568/QĐ-TTg 2013): 1, 2, 3A, 3B, 4, 4B, 5, 6.
--    Toạ độ ga quy hoạch là số liệu xấp xỉ để dựng sơ đồ, quãng đường tính theo đường chim bay x 1,1.
--
-- Idempotent và không ghi đè dữ liệu admin đã sửa:
--   * Tuyến đã có (theo code) chỉ được bổ sung thuộc tính quy hoạch còn trống; giữ nguyên tên, màu, trạng thái.
--   * Ga đã có (theo code) giữ nguyên.
--   * Tuyến đã có ga thì không thêm ga.

ALTER TABLE metro_line DROP CONSTRAINT IF EXISTS metro_line_status_check;
ALTER TABLE metro_line
    ADD CONSTRAINT metro_line_status_check
    CHECK (status IN ('ACTIVE', 'INACTIVE', 'UNDER_CONSTRUCTION', 'PLANNED'));
ALTER TABLE metro_line ALTER COLUMN status SET DEFAULT 'PLANNED';

ALTER TABLE metro_line
    ADD COLUMN IF NOT EXISTS line_number VARCHAR(10),
    ADD COLUMN IF NOT EXISTS display_order INT,
    ADD COLUMN IF NOT EXISTS planned_length_km DECIMAL(7,2)
        CHECK (planned_length_km IS NULL OR planned_length_km > 0),
    ADD COLUMN IF NOT EXISTS planned_station_count INT
        CHECK (planned_station_count IS NULL OR planned_station_count > 0),
    ADD COLUMN IF NOT EXISTS expected_open_year INT
        CHECK (expected_open_year IS NULL OR expected_open_year BETWEEN 1990 AND 2100),
    ADD COLUMN IF NOT EXISTS opened_at DATE,
    ADD COLUMN IF NOT EXISTS plan_source VARCHAR(255);

COMMENT ON COLUMN metro_line.line_number IS 'Số hiệu tuyến theo quy hoạch: 1, 2, 3A...';
COMMENT ON COLUMN metro_line.display_order IS 'Thứ tự hiển thị trên sơ đồ tổng quát';
COMMENT ON COLUMN metro_line.planned_length_km IS 'Chiều dài theo quy hoạch (km)';
COMMENT ON COLUMN metro_line.planned_station_count IS 'Số ga theo quy hoạch';
COMMENT ON COLUMN metro_line.expected_open_year IS 'Năm dự kiến đưa vào khai thác';
COMMENT ON COLUMN metro_line.opened_at IS 'Ngày đưa vào khai thác (tự ghi khi chuyển sang ACTIVE lần đầu)';
COMMENT ON COLUMN metro_line.plan_source IS 'Văn bản quy hoạch làm căn cứ';

CREATE INDEX IF NOT EXISTS idx_metro_line_display_order ON metro_line (display_order);

-- ---------- Tuyến ----------
CREATE TEMP TABLE mp_line (
    code VARCHAR(20), line_number VARCHAR(10), display_order INT, name_line VARCHAR(100), color_hex VARCHAR(7),
    description TEXT, status VARCHAR(20), planned_length_km DECIMAL(7,2), planned_station_count INT,
    expected_open_year INT, opened_at DATE
) ON COMMIT DROP;

INSERT INTO mp_line VALUES
    ('BTS-01',  '1',  1, 'Bến Thành - Suối Tiên', '#00AEEF',
     'Tuyến Metro số 1 Bến Thành - Suối Tiên, khoảng 19.7 km với 14 nhà ga.',
     'ACTIVE', 19.70, 14, 2024, DATE '2024-12-22'),
    ('BTS-02',  '2',  2, 'Bến Thành - Tham Lương', '#E4002B',
     'Tuyến Metro số 2 giai đoạn 1 Bến Thành - Tham Lương, khoảng 11,3 km với 11 nhà ga.',
     'UNDER_CONSTRUCTION', 11.30, 11, 2030, NULL),
    ('BTS-03A', '3A', 3, 'Bến Thành - Tân Kiên', '#F58220',
     'Tuyến Metro số 3A Bến Thành - Tân Kiên qua Phạm Ngũ Lão, Ngã sáu Cộng Hòa, Hùng Vương, Kinh Dương Vương.',
     'PLANNED', 19.80, 10, 2035, NULL),
    ('BTS-03B', '3B', 4, 'Ngã sáu Cộng Hòa - Hiệp Bình Phước', '#8DC63F',
     'Tuyến Metro số 3B Ngã sáu Cộng Hòa - Hiệp Bình Phước qua Hồ Con Rùa, Thảo Cầm Viên, Hàng Xanh.',
     'PLANNED', 12.10, 9, 2035, NULL),
    ('BTS-04',  '4',  5, 'Thạnh Xuân - Khu đô thị Hiệp Phước', '#FFC20E',
     'Tuyến Metro số 4 Thạnh Xuân - Khu đô thị Hiệp Phước qua Gò Vấp, Phú Nhuận, Bến Thành, Quận 4, Nhà Bè.',
     'PLANNED', 36.20, 13, 2035, NULL),
    ('BTS-04B', '4B', 6, 'Công viên Gia Định - Lăng Cha Cả', '#A05EB5',
     'Tuyến Metro số 4B Công viên Gia Định - Lăng Cha Cả, nối sân bay Tân Sơn Nhất.',
     'PLANNED', 3.20, 3, 2035, NULL),
    ('BTS-05',  '5',  7, 'Bến xe Cần Giuộc mới - Cầu Sài Gòn', '#00A651',
     'Tuyến Metro số 5 Bến xe Cần Giuộc mới - Cầu Sài Gòn qua Bảy Hiền, Lăng Cha Cả, Phú Nhuận, Hàng Xanh.',
     'PLANNED', 23.40, 12, 2035, NULL),
    ('BTS-06',  '6',  8, 'Bà Quẹo - Vòng xoay Phú Lâm', '#8B5E3C',
     'Tuyến Metro số 6 Bà Quẹo - Vòng xoay Phú Lâm qua Âu Cơ, Lũy Bán Bích, Tân Hóa.',
     'PLANNED', 6.80, 5, 2035, NULL);

INSERT INTO metro_line (code, name_line, color_hex, description, status, line_number, display_order,
                        planned_length_km, planned_station_count, expected_open_year, opened_at, plan_source)
SELECT code, name_line, color_hex, description, status, line_number, display_order,
       planned_length_km, planned_station_count, expected_open_year, opened_at, 'QĐ 568/QĐ-TTg (2013)'
FROM mp_line
ON CONFLICT (code) DO UPDATE
SET line_number = COALESCE(metro_line.line_number, EXCLUDED.line_number),
    display_order = COALESCE(metro_line.display_order, EXCLUDED.display_order),
    planned_length_km = COALESCE(metro_line.planned_length_km, EXCLUDED.planned_length_km),
    planned_station_count = COALESCE(metro_line.planned_station_count, EXCLUDED.planned_station_count),
    expected_open_year = COALESCE(metro_line.expected_open_year, EXCLUDED.expected_open_year),
    -- Chỉ ghi ngày khai thác cho tuyến đang ACTIVE.
    opened_at = COALESCE(metro_line.opened_at,
                         CASE WHEN metro_line.status = 'ACTIVE' THEN EXCLUDED.opened_at END),
    plan_source = COALESCE(metro_line.plan_source, EXCLUDED.plan_source),
    updated_at = CURRENT_TIMESTAMP;

-- Tuyến admin tạo thêm trước đây chưa có thứ tự: xếp sau các tuyến quy hoạch.
UPDATE metro_line
SET display_order = 100 + id
WHERE display_order IS NULL;

-- ---------- Ga ----------
-- Ga tuyến 2 (khớp seed/metro-line2-seed.sql) và ga quy hoạch các tuyến 3A-6.
INSERT INTO station (code, name_station, latitude, longitude, district, is_interchange, status)
VALUES
    ('ST015', 'Tao Đàn', 10.7742000, 106.6925000, 'Quận 1', FALSE, 'ACTIVE'),
    ('ST016', 'Dân Chủ', 10.7760000, 106.6830000, 'Quận 3', FALSE, 'ACTIVE'),
    ('ST017', 'Hòa Hưng', 10.7794000, 106.6722000, 'Quận 10', FALSE, 'ACTIVE'),
    ('ST018', 'Lê Thị Riêng', 10.7838000, 106.6668000, 'Quận 10', FALSE, 'ACTIVE'),
    ('ST019', 'Phạm Văn Hai', 10.7905000, 106.6590000, 'Tân Bình', FALSE, 'ACTIVE'),
    ('ST020', 'Bảy Hiền', 10.7935000, 106.6527000, 'Tân Bình', FALSE, 'ACTIVE'),
    ('ST021', 'Nguyễn Hồng Đào', 10.7945000, 106.6440000, 'Tân Bình', FALSE, 'ACTIVE'),
    ('ST022', 'Tân Bình', 10.8005000, 106.6370000, 'Tân Bình', FALSE, 'ACTIVE'),
    ('ST023', 'Bà Queo', 10.8130000, 106.6230000, 'Tân Phú', FALSE, 'ACTIVE'),
    ('ST024', 'Tham Lương', 10.8330000, 106.6150000, 'Quận 12', FALSE, 'ACTIVE'),
    -- 3A
    ('L3A-02', 'Phạm Ngũ Lão', 10.7680000, 106.6935000, 'Quận 1', FALSE, 'ACTIVE'),
    ('L3A-03', 'Ngã sáu Cộng Hòa', 10.7650000, 106.6815000, 'Quận 3', FALSE, 'ACTIVE'),
    ('L3A-04', 'Hòa Bình', 10.7590000, 106.6700000, 'Quận 5', FALSE, 'ACTIVE'),
    ('L3A-05', 'Chợ Lớn', 10.7540000, 106.6600000, 'Quận 5', FALSE, 'ACTIVE'),
    ('L3A-06', 'Thuận Kiều', 10.7525000, 106.6460000, 'Quận 6', FALSE, 'ACTIVE'),
    ('L3A-07', 'Phú Lâm', 10.7505000, 106.6320000, 'Quận 6', FALSE, 'ACTIVE'),
    ('L3A-08', 'Bến xe Miền Tây', 10.7420000, 106.6190000, 'Bình Tân', FALSE, 'ACTIVE'),
    ('L3A-09', 'An Lạc', 10.7285000, 106.6095000, 'Bình Tân', FALSE, 'ACTIVE'),
    ('L3A-10', 'Tân Kiên', 10.7120000, 106.5850000, 'Bình Chánh', FALSE, 'ACTIVE'),
    -- 3B
    ('L3B-03', 'Hồ Con Rùa', 10.7826000, 106.6958000, 'Quận 3', FALSE, 'ACTIVE'),
    ('L3B-04', 'Thảo Cầm Viên', 10.7875000, 106.7050000, 'Quận 1', FALSE, 'ACTIVE'),
    ('L3B-05', 'Thị Nghè', 10.7930000, 106.7135000, 'Bình Thạnh', FALSE, 'ACTIVE'),
    ('L3B-06', 'Hàng Xanh', 10.8015000, 106.7115000, 'Bình Thạnh', FALSE, 'ACTIVE'),
    ('L3B-07', 'Xô Viết Nghệ Tĩnh', 10.8120000, 106.7095000, 'Bình Thạnh', FALSE, 'ACTIVE'),
    ('L3B-08', 'Bình Triệu', 10.8310000, 106.7110000, 'Thành phố Thủ Đức', FALSE, 'ACTIVE'),
    ('L3B-09', 'Hiệp Bình Phước', 10.8460000, 106.7190000, 'Thành phố Thủ Đức', FALSE, 'ACTIVE'),
    -- 4
    ('L4-01', 'Thạnh Xuân', 10.8740000, 106.6800000, 'Quận 12', FALSE, 'ACTIVE'),
    ('L4-02', 'Ngã tư Ga', 10.8620000, 106.6800000, 'Quận 12', FALSE, 'ACTIVE'),
    ('L4-03', 'An Nhơn', 10.8410000, 106.6780000, 'Gò Vấp', FALSE, 'ACTIVE'),
    ('L4-04', 'Gò Vấp', 10.8280000, 106.6790000, 'Gò Vấp', FALSE, 'ACTIVE'),
    ('L4-05', 'Công viên Gia Định', 10.8120000, 106.6800000, 'Gò Vấp', FALSE, 'ACTIVE'),
    ('L4-06', 'Phú Nhuận', 10.7990000, 106.6800000, 'Phú Nhuận', FALSE, 'ACTIVE'),
    ('L4-07', 'Cầu Kiệu', 10.7900000, 106.6900000, 'Quận 3', FALSE, 'ACTIVE'),
    ('L4-09', 'Khánh Hội', 10.7600000, 106.7020000, 'Quận 4', FALSE, 'ACTIVE'),
    ('L4-10', 'Tân Hưng', 10.7470000, 106.7000000, 'Quận 7', FALSE, 'ACTIVE'),
    ('L4-11', 'Nguyễn Văn Linh', 10.7290000, 106.7020000, 'Quận 7', FALSE, 'ACTIVE'),
    ('L4-12', 'Phước Kiển', 10.7040000, 106.7050000, 'Nhà Bè', FALSE, 'ACTIVE'),
    ('L4-13', 'Hiệp Phước', 10.6400000, 106.7500000, 'Nhà Bè', FALSE, 'ACTIVE'),
    -- 4B
    ('L4B-02', 'Sân bay Tân Sơn Nhất', 10.8140000, 106.6640000, 'Tân Bình', FALSE, 'ACTIVE'),
    ('L4B-03', 'Lăng Cha Cả', 10.8000000, 106.6600000, 'Tân Bình', FALSE, 'ACTIVE'),
    -- 5
    ('L5-01', 'Bến xe Cần Giuộc mới', 10.6900000, 106.6400000, 'Bình Chánh', FALSE, 'ACTIVE'),
    ('L5-02', 'Bình Hưng', 10.7180000, 106.6560000, 'Bình Chánh', FALSE, 'ACTIVE'),
    ('L5-03', 'Tùng Thiện Vương', 10.7440000, 106.6590000, 'Quận 8', FALSE, 'ACTIVE'),
    ('L5-05', 'Lý Thường Kiệt', 10.7680000, 106.6560000, 'Quận 10', FALSE, 'ACTIVE'),
    ('L5-08', 'Hoàng Văn Thụ', 10.7990000, 106.6720000, 'Phú Nhuận', FALSE, 'ACTIVE'),
    ('L5-10', 'Phan Đăng Lưu', 10.8030000, 106.6950000, 'Bình Thạnh', FALSE, 'ACTIVE'),
    ('L5-12', 'Cầu Sài Gòn', 10.7990000, 106.7240000, 'Bình Thạnh', FALSE, 'ACTIVE'),
    -- 6
    ('L6-02', 'Âu Cơ', 10.7920000, 106.6370000, 'Tân Phú', FALSE, 'ACTIVE'),
    ('L6-03', 'Lũy Bán Bích', 10.7790000, 106.6340000, 'Tân Phú', FALSE, 'ACTIVE'),
    ('L6-04', 'Tân Hóa', 10.7650000, 106.6340000, 'Tân Phú', FALSE, 'ACTIVE')
ON CONFLICT (code) DO NOTHING;

-- ---------- Thứ tự ga trên tuyến ----------
CREATE TEMP TABLE mp_stop (line_code VARCHAR(20), station_order INT, station_code VARCHAR(20)) ON COMMIT DROP;
INSERT INTO mp_stop VALUES
    ('BTS-02', 1, 'ST001'), ('BTS-02', 2, 'ST015'), ('BTS-02', 3, 'ST016'), ('BTS-02', 4, 'ST017'),
    ('BTS-02', 5, 'ST018'), ('BTS-02', 6, 'ST019'), ('BTS-02', 7, 'ST020'), ('BTS-02', 8, 'ST021'),
    ('BTS-02', 9, 'ST022'), ('BTS-02', 10, 'ST023'), ('BTS-02', 11, 'ST024'),

    ('BTS-03A', 1, 'ST001'), ('BTS-03A', 2, 'L3A-02'), ('BTS-03A', 3, 'L3A-03'), ('BTS-03A', 4, 'L3A-04'),
    ('BTS-03A', 5, 'L3A-05'), ('BTS-03A', 6, 'L3A-06'), ('BTS-03A', 7, 'L3A-07'), ('BTS-03A', 8, 'L3A-08'),
    ('BTS-03A', 9, 'L3A-09'), ('BTS-03A', 10, 'L3A-10'),

    ('BTS-03B', 1, 'L3A-03'), ('BTS-03B', 2, 'ST015'), ('BTS-03B', 3, 'L3B-03'), ('BTS-03B', 4, 'L3B-04'),
    ('BTS-03B', 5, 'L3B-05'), ('BTS-03B', 6, 'L3B-06'), ('BTS-03B', 7, 'L3B-07'), ('BTS-03B', 8, 'L3B-08'),
    ('BTS-03B', 9, 'L3B-09'),

    ('BTS-04', 1, 'L4-01'), ('BTS-04', 2, 'L4-02'), ('BTS-04', 3, 'L4-03'), ('BTS-04', 4, 'L4-04'),
    ('BTS-04', 5, 'L4-05'), ('BTS-04', 6, 'L4-06'), ('BTS-04', 7, 'L4-07'), ('BTS-04', 8, 'ST001'),
    ('BTS-04', 9, 'L4-09'), ('BTS-04', 10, 'L4-10'), ('BTS-04', 11, 'L4-11'), ('BTS-04', 12, 'L4-12'),
    ('BTS-04', 13, 'L4-13'),

    ('BTS-04B', 1, 'L4-05'), ('BTS-04B', 2, 'L4B-02'), ('BTS-04B', 3, 'L4B-03'),

    ('BTS-05', 1, 'L5-01'), ('BTS-05', 2, 'L5-02'), ('BTS-05', 3, 'L5-03'), ('BTS-05', 4, 'L3A-05'),
    ('BTS-05', 5, 'L5-05'), ('BTS-05', 6, 'ST020'), ('BTS-05', 7, 'L4B-03'), ('BTS-05', 8, 'L5-08'),
    ('BTS-05', 9, 'L4-06'), ('BTS-05', 10, 'L5-10'), ('BTS-05', 11, 'L3B-06'), ('BTS-05', 12, 'L5-12'),

    ('BTS-06', 1, 'ST023'), ('BTS-06', 2, 'L6-02'), ('BTS-06', 3, 'L6-03'), ('BTS-06', 4, 'L6-04'),
    ('BTS-06', 5, 'L3A-07');

-- Quãng đường = đường chim bay x 1,1 (đường ray không thẳng); thời gian chạy 60 giây/km như tuyến 1.
INSERT INTO line_station (line_id, station_id, station_order, distance_from_prev_km,
                          travel_time_from_prev_seconds, dwell_time_seconds)
SELECT line_id, station_id, station_order, distance_km, ROUND(distance_km * 60)::INT, 30
FROM (
    SELECT ml.id AS line_id, s.id AS station_id, p.station_order,
           COALESCE(ROUND((2 * 6371 * ASIN(SQRT(
               POWER(SIN(RADIANS(s.latitude - LAG(s.latitude) OVER w) / 2), 2)
               + COS(RADIANS(LAG(s.latitude) OVER w)) * COS(RADIANS(s.latitude))
                 * POWER(SIN(RADIANS(s.longitude - LAG(s.longitude) OVER w) / 2), 2)
           )) * 1.1)::NUMERIC, 3), 0) AS distance_km
    FROM mp_stop p
    JOIN metro_line ml ON ml.code = p.line_code
    JOIN station s ON s.code = p.station_code
    WHERE NOT EXISTS (SELECT 1 FROM line_station x WHERE x.line_id = ml.id)
    WINDOW w AS (PARTITION BY ml.id ORDER BY p.station_order)
) route;

-- ---------- Chuyển tuyến tại ga dùng chung (hai chiều) ----------
INSERT INTO line_transfer (station_id, from_line_id, to_line_id, transfer_time_minutes, status)
SELECT a.station_id, a.line_id, b.line_id, 5, 'ACTIVE'
FROM line_station a
JOIN line_station b ON b.station_id = a.station_id AND b.line_id <> a.line_id
JOIN metro_line la ON la.id = a.line_id
JOIN metro_line lb ON lb.id = b.line_id
WHERE (la.code IN (SELECT code FROM mp_line) AND lb.code IN (SELECT code FROM mp_line))
  AND NOT EXISTS (SELECT 1 FROM line_transfer x
                  WHERE x.station_id = a.station_id AND x.from_line_id = a.line_id AND x.to_line_id = b.line_id);
