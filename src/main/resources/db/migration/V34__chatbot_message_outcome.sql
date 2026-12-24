-- Ghi kết quả từng câu trả lời của chatbot (outcome) để quản trị đo chất lượng: lọc câu chưa trả lời được,
-- bổ sung FAQ. Chỉ ghi nhận, không đổi cách chatbot trả lời.
ALTER TABLE chatbot_message ADD COLUMN outcome VARCHAR(20)
    CHECK (outcome IS NULL OR outcome IN ('ANSWERED', 'CLARIFICATION', 'FAQ_FALLBACK', 'UNAVAILABLE'));
CREATE INDEX idx_chatbot_message_bot_created ON chatbot_message (created_at DESC) WHERE sender = 'BOT';
