-- 演示数据：密码均为 BCrypt 哈希
--   admin / admin123
INSERT INTO nm_user (username, password_hash, email, real_name, role)
VALUES ('admin', '$2a$10$gmqR3Exbk/TOzRAyf9oW2OMmgFn/Dx1GX19Dptv66CIjx/oeTOVlG', 'admin@example.com', '系统管理员', 'admin')
ON CONFLICT (username) DO NOTHING;

INSERT INTO oauth_client (client_id, client_secret, redirect_uri, client_name)
VALUES ('demo-app', '$2a$10$1AXe8dKhFaLk5WY8ED6ATuVO8kDuEnXxR/Cfi6pxYLedCuLIhBwpe', 'http://localhost:8080/oauth/callback.html', '演示客户端')
ON CONFLICT (client_id) DO NOTHING;
