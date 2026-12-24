-- ĐỀ XUẤT, CHƯA ÁP DỤNG. Không nằm trong Flyway (chatbot.md, "Nguyên tắc đưa vào hoạt động").
-- Thử nghiệm: kho tri thức tìm được cả khi người dùng gõ không dấu ("gia ve sinh vien" khớp "giá vé sinh viên").
-- search_vector gộp thêm bản đã bỏ dấu; translate() và lower() là hàm IMMUTABLE nên dùng được trong cột sinh.
-- Đi cùng cờ app.chatbot.accuracy.enabled=true. Khi đánh giá đạt và nhóm đồng ý: chép thành migration
-- V<n>__chatbot_faq_unaccented_search.sql trong src/main/resources/db/migration.
-- Đã thử trên Postgres cục bộ 20/12/2026: "gia ve sinh vien" khớp FAQ có dấu.

ALTER TABLE chatbot_faq DROP COLUMN search_vector;
ALTER TABLE chatbot_faq ADD COLUMN search_vector TSVECTOR GENERATED ALWAYS AS (
    to_tsvector('simple', question || ' ' || answer || ' ' || coalesce(keywords, ''))
    || to_tsvector('simple', translate(lower(question || ' ' || answer || ' ' || coalesce(keywords, '')),
        'àáâãèéêìíòóôõùúýăđĩũơưạảấầẩẫậắằẳẵặẹẻẽếềểễệỉịọỏốồổỗộớờởỡợụủứừửữựỳỵỷỹ',
        'aaaaeeeiioooouuyadiuouaaaaaaaaaaaaeeeeeeeeiioooooooooooouuuuuuuyyyy'))
) STORED;
CREATE INDEX idx_chatbot_faq_search ON chatbot_faq USING GIN (search_vector);
