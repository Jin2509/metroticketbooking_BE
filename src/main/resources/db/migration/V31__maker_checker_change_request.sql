-- ============================================================
-- V31: Duyệt hai lớp (maker-checker) cho quy tắc xác thực sinh viên và tham số hệ thống.
-- Admin chỉ ĐỀ XUẤT thay đổi; Manager duyệt thì mới có hiệu lực. Người duyệt phải khác người đề xuất.
-- ============================================================

INSERT INTO permission (code, description) VALUES
    ('STUDENT_POLICY_APPROVE', 'Duyệt thay đổi quy tắc xác thực sinh viên do Admin đề xuất'),
    ('SYSTEM_PARAM_APPROVE',   'Duyệt thay đổi tham số hệ thống do Admin đề xuất')
ON CONFLICT (code) DO NOTHING;

-- Chỉ MANAGER (không cấp cho ADMIN để người đề xuất không tự duyệt được)
INSERT INTO role_permission (role_id, permission_id)
SELECT r.id, p.id FROM role r JOIN permission p ON p.code IN ('STUDENT_POLICY_APPROVE', 'SYSTEM_PARAM_APPROVE')
WHERE r.code = 'MANAGER'
ON CONFLICT DO NOTHING;

CREATE TABLE change_request (
    id            UUID         PRIMARY KEY,
    type          VARCHAR(30)  NOT NULL CHECK (type IN ('STUDENT_POLICY', 'SYSTEM_PARAM')),
    -- đối tượng bị đổi: 'POLICY' với quy tắc sinh viên, mã tham số với tham số hệ thống
    target_key    VARCHAR(100) NOT NULL,
    summary       VARCHAR(1000) NOT NULL,
    -- nội dung đề xuất (JSON) để áp dụng khi được duyệt
    payload       TEXT         NOT NULL,
    -- phiên bản của đối tượng lúc đề xuất (quy tắc sinh viên): đổi trong lúc chờ duyệt thì đề xuất cũ không áp dụng được
    base_version  BIGINT,
    status        VARCHAR(20)  NOT NULL CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED')),
    proposed_by   UUID         REFERENCES app_user (id) ON DELETE SET NULL,
    proposed_at   TIMESTAMPTZ  NOT NULL,
    reviewed_by   UUID         REFERENCES app_user (id) ON DELETE SET NULL,
    reviewed_at   TIMESTAMPTZ,
    review_note   VARCHAR(1000)
);

-- Mỗi đối tượng chỉ có một đề xuất đang chờ
CREATE UNIQUE INDEX ux_change_request_pending ON change_request (type, target_key) WHERE status = 'PENDING';
CREATE INDEX idx_change_request_status ON change_request (status, proposed_at DESC);
