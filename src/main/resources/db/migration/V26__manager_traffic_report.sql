-- Manager được xem và xuất báo cáo lưu lượng hành khách (chốt đặc tả 25/11/2026).
INSERT INTO role_permission (role_id, permission_id)
SELECT r.id, p.id FROM role r JOIN permission p ON p.code IN ('REPORT_TRAFFIC_VIEW', 'REPORT_EXPORT')
WHERE r.code = 'MANAGER'
ON CONFLICT DO NOTHING;
