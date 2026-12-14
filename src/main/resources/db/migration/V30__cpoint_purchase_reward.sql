-- CPoint khi mua vé: mỗi loại vé có số điểm được cộng khi vé được kích hoạt (đã thanh toán)
ALTER TABLE ticket_product ADD COLUMN cpoint_reward INT NOT NULL DEFAULT 0
    CHECK (cpoint_reward BETWEEN 0 AND 100000);

-- Vé lượt 30 điểm, vé 1 ngày 100 điểm; vé dài hơn tính theo thời lượng (Quản trị sửa lại được trên từng loại vé)
UPDATE ticket_product SET cpoint_reward = CASE
    WHEN single_journey THEN 30
    WHEN duration_unit = 'DAY' THEN 100 * duration_value
    WHEN duration_unit = 'WEEK' THEN 500 * duration_value
    WHEN duration_unit = 'MONTH' THEN 1500 * duration_value
    ELSE 0 END;

-- Đổi điểm theo bội số: 1000 điểm = 1.000 đồng
INSERT INTO system_param (param_key, param_group, param_value, description, effective_from) VALUES
    ('CPOINT_REDEEM_STEP', 'green_journey', '1000',
     'Dùng CPoint theo bội số của giá trị này (1 điểm = 1 đồng, mặc định 1000 điểm = 1.000 đồng)', '2020-01-01T00:00:00Z')
ON CONFLICT DO NOTHING;
