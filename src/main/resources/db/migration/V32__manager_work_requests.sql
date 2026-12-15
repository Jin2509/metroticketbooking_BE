-- Persist Manager-to-Admin work requests and grant role-specific actions.
INSERT INTO permission (code, description) VALUES
    ('WORK_REQUEST_VIEW', 'Xem yêu cầu công việc'),
    ('WORK_REQUEST_CREATE', 'Tạo yêu cầu công việc cho Admin'),
    ('WORK_REQUEST_HANDLE', 'Nhận và xử lý yêu cầu công việc'),
    ('WORK_REQUEST_RESPOND', 'Bổ sung thông tin, xác nhận hoặc mở lại yêu cầu công việc')
ON CONFLICT (code) DO NOTHING;

INSERT INTO role_permission (role_id, permission_id)
SELECT r.id, p.id
FROM role r
JOIN permission p ON p.code IN ('WORK_REQUEST_VIEW', 'WORK_REQUEST_HANDLE')
WHERE r.code = 'ADMIN'
ON CONFLICT DO NOTHING;

INSERT INTO role_permission (role_id, permission_id)
SELECT r.id, p.id
FROM role r
JOIN permission p ON p.code IN ('WORK_REQUEST_VIEW', 'WORK_REQUEST_CREATE', 'WORK_REQUEST_RESPOND')
WHERE r.code = 'MANAGER'
ON CONFLICT DO NOTHING;

CREATE TABLE work_request (
    id                UUID         PRIMARY KEY,
    category          VARCHAR(30)  NOT NULL CHECK (category IN (
        'TICKET_TYPE', 'PARKING_LOT', 'PARKING_PRICE', 'GREEN_POLICY', 'OPERATION',
        'TRAIN', 'ACCOUNT', 'ASSIGNMENT', 'STATION', 'LINE', 'SCHOOL', 'SYSTEM_PARAM',
        'ANNOUNCEMENT', 'OTHER'
    )),
    title             VARCHAR(120) NOT NULL,
    description       TEXT         NOT NULL,
    priority          VARCHAR(20)  NOT NULL CHECK (priority IN ('LOW', 'NORMAL', 'HIGH', 'URGENT')),
    due_date          DATE,
    status            VARCHAR(20)  NOT NULL CHECK (status IN (
        'OPEN', 'IN_PROGRESS', 'NEEDS_INFO', 'RESOLVED', 'DONE', 'DECLINED'
    )),
    created_by        UUID         NOT NULL REFERENCES app_user (id) ON DELETE RESTRICT,
    created_at        TIMESTAMPTZ  NOT NULL,
    handled_by        UUID         REFERENCES app_user (id) ON DELETE SET NULL,
    info_request      TEXT,
    manager_response  TEXT,
    resolution        TEXT,
    reopen_reason     TEXT,
    updated_at        TIMESTAMPTZ  NOT NULL
);

CREATE INDEX idx_work_request_status_created ON work_request (status, created_at DESC);
CREATE INDEX idx_work_request_creator_created ON work_request (created_by, created_at DESC);
