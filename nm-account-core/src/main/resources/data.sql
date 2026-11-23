-- 演示数据（仅演示用 OAuth 客户端；不含任何账号）
--
-- 管理员账号不再由脚本预置：
-- 首次启动且 nm_user 为空时，由 DatabaseInitializer 创建 admin——
--   · 设置了环境变量 INIT_ADMIN_PASSWORD → 使用该密码；
--   · 未设置 → 生成一次性随机密码并输出到启动日志（WARN 级别）。
-- 这样避免「默认口令随脚本进入生产」的风险。

INSERT INTO oauth_client (client_id, client_secret, redirect_uri, client_name)
VALUES ('demo-app', '$2a$10$1AXe8dKhFaLk5WY8ED6ATuVO8kDuEnXxR/Cfi6pxYLedCuLIhBwpe', 'http://localhost:8080/oauth/callback.html', '演示客户端')
ON CONFLICT (client_id) DO NOTHING;
