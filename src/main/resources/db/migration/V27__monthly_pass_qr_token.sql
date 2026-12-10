-- QR vé tháng gửi xe: token ngẫu nhiên khó đoán (giống đặt chỗ gửi xe), không dùng mã vé tháng PMxxxxxxxx
-- vì mã này ngắn và hiện cho nhân viên/trên lịch sử gửi xe.
ALTER TABLE parking_monthly_pass ADD COLUMN qr_token VARCHAR(64);

-- Vé cũ: 2 UUID v4 (nguồn ngẫu nhiên mạnh của PostgreSQL) ghép lại = 64 ký tự hex
UPDATE parking_monthly_pass
SET qr_token = replace(gen_random_uuid()::text, '-', '') || replace(gen_random_uuid()::text, '-', '')
WHERE qr_token IS NULL;

ALTER TABLE parking_monthly_pass ALTER COLUMN qr_token SET NOT NULL;
ALTER TABLE parking_monthly_pass ADD CONSTRAINT uk_parking_monthly_pass_qr_token UNIQUE (qr_token);
