-- Các điểm (ga, địa danh, tiện ích, trạm bus) mà câu trả lời của chatbot nhắc tới, dạng JSON,
-- để frontend hiển thị thành chip bấm xem trên bản đồ, kể cả khi mở lại lịch sử hội thoại.
ALTER TABLE chatbot_message ADD COLUMN IF NOT EXISTS map_items TEXT;
