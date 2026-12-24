-- ĐỀ XUẤT, CHƯA ÁP DỤNG. Không nằm trong Flyway (chatbot.md, "Nguyên tắc đưa vào hoạt động"); khi nhóm duyệt xong,
-- chép thành migration V<n>__planned_station_coordinates.sql trong src/main/resources/db/migration.
-- Sinh bởi `python -m crawl coords --sql` (ml_overcrowded_station). Nguồn từng ga: configs/station_coords.csv.
-- Dời tọa độ ga quy hoạch về vị trí theo nguồn mở (Wikidata, OpenStreetMap, Nominatim).
-- Chỉ đổi ga còn giữ tọa độ ước lượng lúc seed; ga đang khai thác không bị động tới.
--
--   L3A-02 Phạm Ngũ Lão: nominatim way/285894645, LOW, lệch 177 m
--   L3A-03 Ngã sáu Cộng Hòa: nominatim node/11710261025, LOW, lệch 52 m
--   L3A-06 Thuận Kiều: nominatim way/1474137786, LOW, lệch 811 m
--   L3A-08 Bến xe Miền Tây: nominatim node/11757081910, LOW, lệch 12 m
--   L3A-10 Tân Kiên: nominatim way/597712885, LOW, lệch 514 m
--   L3B-03 Hồ Con Rùa: nominatim node/1770193841, LOW, lệch 10 m
--   L3B-04 Thảo Cầm Viên: nominatim node/8995806239, LOW, lệch 238 m
--   L3B-06 Hàng Xanh: nominatim way/1265471308, LOW, lệch 17 m
--   L3B-07 Xô Viết Nghệ Tĩnh: nominatim way/58416052, LOW, lệch 404 m
--   L3B-08 Bình Triệu: nominatim node/2891038201, LOW, lệch 672 m
--   L3B-09 Hiệp Bình Phước: nominatim way/331794262, LOW, lệch 773 m
--   L4-02 Ngã tư Ga: nominatim way/1429698893, LOW, lệch 60 m
--   L4-04 Gò Vấp: nominatim node/2893771497, LOW, lệch 1484 m
--   L4-05 Công viên Gia Định: nominatim relation/17583696, LOW, lệch 609 m
--   L4B-02 Sân bay Tân Sơn Nhất: nominatim way/54242195, LOW, lệch 382 m
--   L4B-03 Lăng Cha Cả: nominatim way/1225349640, LOW, lệch 113 m
--   L5-03 Tùng Thiện Vương: nominatim way/193514960, LOW, lệch 212 m
--   L5-05 Lý Thường Kiệt: nominatim way/1163556205, LOW, lệch 678 m
--   L5-08 Hoàng Văn Thụ: nominatim way/330071250, LOW, lệch 826 m
--   L5-10 Phan Đăng Lưu: nominatim way/1207642913, LOW, lệch 150 m
--   L5-12 Cầu Sài Gòn: nominatim way/1274933688, LOW, lệch 333 m
--   L6-02 Âu Cơ: nominatim way/1266119093, LOW, lệch 555 m
--   L6-03 Lũy Bán Bích: nominatim way/692140645, LOW, lệch 382 m

CREATE TEMP TABLE coord_fix (
    code    VARCHAR(20) PRIMARY KEY,
    old_lat DECIMAL(10,7) NOT NULL,
    old_lon DECIMAL(10,7) NOT NULL,
    new_lat DECIMAL(10,7) NOT NULL,
    new_lon DECIMAL(10,7) NOT NULL
) ON COMMIT DROP;

INSERT INTO coord_fix (code, old_lat, old_lon, new_lat, new_lon) VALUES
    ('L3A-02', 10.768, 106.6935, 10.768106, 106.691885),
    ('L3A-03', 10.765, 106.6815, 10.765431, 106.681676),
    ('L3A-06', 10.7525, 106.646, 10.753246, 106.653385),
    ('L3A-08', 10.742, 106.619, 10.741968, 106.619104),
    ('L3A-10', 10.712, 106.585, 10.71382, 106.589326),
    ('L3B-03', 10.7826, 106.6958, 10.782588, 106.695889),
    ('L3B-04', 10.7875, 106.705, 10.789606, 106.70459),
    ('L3B-06', 10.8015, 106.7115, 10.801649, 106.711504),
    ('L3B-07', 10.812, 106.7095, 10.809742, 106.7124),
    ('L3B-08', 10.831, 106.711, 10.827348, 106.715907),
    ('L3B-09', 10.846, 106.719, 10.852558, 106.721353),
    ('L4-02', 10.862, 106.68, 10.861479, 106.680145),
    ('L4-04', 10.828, 106.679, 10.815869, 106.684675),
    ('L4-05', 10.812, 106.68, 10.812466, 106.674442),
    ('L4B-02', 10.814, 106.664, 10.81065, 106.664776),
    ('L4B-03', 10.8, 106.66, 10.800238, 106.661009),
    ('L5-03', 10.744, 106.659, 10.744959, 106.657324),
    ('L5-05', 10.768, 106.656, 10.774005, 106.657083),
    ('L5-08', 10.799, 106.672, 10.800468, 106.664588),
    ('L5-10', 10.803, 106.695, 10.803038, 106.693625),
    ('L5-12', 10.799, 106.724, 10.798876, 106.727045),
    ('L6-02', 10.792, 106.637, 10.788556, 106.640682),
    ('L6-03', 10.779, 106.634, 10.775626, 106.633323);

CREATE TEMP TABLE coord_moved (station_id BIGINT PRIMARY KEY) ON COMMIT DROP;

WITH moved AS (
    UPDATE station s
    SET latitude = f.new_lat, longitude = f.new_lon
    FROM coord_fix f
    WHERE s.code = f.code AND s.latitude = f.old_lat AND s.longitude = f.old_lon
    RETURNING s.id
)
INSERT INTO coord_moved (station_id) SELECT id FROM moved;

WITH segment AS (
    SELECT ls.id, ls.station_id, ml.status,
           LAG(ls.station_id) OVER w AS prev_station_id,
           ROUND((2 * 6371 * ASIN(SQRT(
               POWER(SIN(RADIANS(s.latitude - LAG(s.latitude) OVER w) / 2), 2)
               + COS(RADIANS(LAG(s.latitude) OVER w)) * COS(RADIANS(s.latitude))
                 * POWER(SIN(RADIANS(s.longitude - LAG(s.longitude) OVER w) / 2), 2)
           )) * 1.1)::NUMERIC, 3) AS distance_km
    FROM line_station ls
    JOIN metro_line ml ON ml.id = ls.line_id
    JOIN station s ON s.id = ls.station_id
    WINDOW w AS (PARTITION BY ls.line_id ORDER BY ls.station_order)
)
UPDATE line_station ls
SET distance_from_prev_km = segment.distance_km,
    travel_time_from_prev_seconds = ROUND(segment.distance_km * 60)::INT
FROM segment
WHERE ls.id = segment.id
  AND segment.prev_station_id IS NOT NULL
  AND segment.status <> 'ACTIVE'
  AND (segment.station_id IN (SELECT station_id FROM coord_moved)
       OR segment.prev_station_id IN (SELECT station_id FROM coord_moved));
