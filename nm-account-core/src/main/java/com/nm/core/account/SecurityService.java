package com.nm.core.account;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 账号安全能力：登录留痕、会话管理、已授权应用与通知中心。
 *
 * <p>会话令牌只对外暴露 8 位前缀（sid），不把完整令牌发送到页面；
 * 撤销时按前缀 + 用户名匹配，避免完整会话凭据出现在前端与日志中。</p>
 */
@Service
public class SecurityService {

    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai"));

    private final JdbcTemplate jdbc;

    public SecurityService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record DeviceInfo(String device, String os, String browser) {
    }

    /** 从 User-Agent 推断设备类型、系统与浏览器（纯字符串匹配，不依赖第三方库）。 */
    public static DeviceInfo parseDevice(String ua) {
        if (ua == null || ua.isBlank()) {
            return new DeviceInfo("未知设备", "未知系统", "未知浏览器");
        }
        String s = ua;
        String os;
        if (s.contains("iPhone") || s.contains("iPad") || s.contains("iPod")) os = "iOS";
        else if (s.contains("Android")) os = "Android";
        else if (s.contains("Mac OS X") || s.contains("Macintosh")) os = "macOS";
        else if (s.contains("Windows")) os = "Windows";
        else if (s.contains("Linux")) os = "Linux";
        else os = "未知系统";

        String device;
        if (s.contains("iPad")) device = "iPad";
        else if (s.contains("iPhone")) device = "iPhone";
        else if (s.contains("Mobile") || s.contains("Android")) device = "手机";
        else if (s.contains("Macintosh") || s.contains("Mac OS X")) device = "Mac";
        else if (s.contains("Windows")) device = "Windows 电脑";
        else if (s.contains("Linux")) device = "Linux 电脑";
        else device = "其他设备";

        String browser;
        if (s.contains("Edg/")) browser = "Edge";
        else if (s.contains("OPR/") || s.contains("Opera")) browser = "Opera";
        else if (s.contains("Firefox/")) browser = "Firefox";
        else if (s.contains("Chrome/") || s.contains("CriOS/")) browser = "Chrome";
        else if (s.contains("Safari/")) browser = "Safari";
        else if (s.contains("curl/")) browser = "curl";
        else browser = "其他浏览器";

        return new DeviceInfo(device, os, browser);
    }

    /**
     * 记录一次登录事件，并在成功时生成「登录提醒」通知。
     *
     * <p>同一用户、同一客户端、同一 IP 在 5 分钟内的重复授权只提醒一次，
     * 避免令牌刷新或重复登录造成通知刷屏；登录事件仍逐条留痕。</p>
     */
    public void recordLogin(String username, String eventType, String clientId,
                            String ip, String userAgent, boolean success, String detail) {
        if (username == null || username.isBlank()) return;
        DeviceInfo d = parseDevice(userAgent);
        String safeIp = ip == null || ip.isBlank() ? "未知 IP" : ip.trim();
        String safeUa = userAgent == null ? "" : userAgent.substring(0, Math.min(500, userAgent.length()));
        jdbc.update("INSERT INTO nm_login_event"
                        + "(username, event_type, client_id, ip, user_agent, device, os, browser, success, detail) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?)",
                username, eventType, clientId, safeIp, safeUa, d.device(), d.os(), d.browser(),
                success, detail);

        if (!success) return;
        Integer recent = jdbc.queryForObject(
                "SELECT count(*) FROM nm_notification WHERE username = ? AND type = 'login_alert' "
                        + "AND created_at > now() - interval '5 minutes' AND body LIKE ?",
                Integer.class, username, "%" + safeIp + "%");
        if (recent != null && recent > 0) return;

        String clientName = "NM Account";
        if (clientId != null && !clientId.isBlank()) {
            List<String> names = jdbc.queryForList(
                    "SELECT client_name FROM oauth_client WHERE client_id = ?", String.class, clientId);
            if (!names.isEmpty() && names.get(0) != null && !names.get(0).isBlank()) {
                clientName = names.get(0);
            } else {
                clientName = clientId;
            }
        }
        String body = "登录时间：" + TIME_FMT.format(Instant.now()) + " (GMT+8)\n"
                + d.device() + " · " + d.browser() + " · " + safeIp;
        jdbc.update("INSERT INTO nm_notification(username, type, title, body, source) VALUES (?,?,?,?,?)",
                username, "login_alert", "登录提醒", body,
                clientName.equals("NM Account") ? "NM Account" : clientName + " · NM Account");
    }

    public int unreadCount(String username) {
        Integer n = jdbc.queryForObject(
                "SELECT count(*) FROM nm_notification WHERE username = ? AND read_at IS NULL",
                Integer.class, username);
        return n == null ? 0 : n;
    }

    /** 仪表盘聚合数据，一次请求返回身份、会话、登录记录、已授权应用与最近通知。 */
    public Map<String, Object> dashboard(String username, String currentToken) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("sessions", sessions(username, currentToken));
        data.put("events", loginEvents(username, 12));
        data.put("apps", authorizedApps(username));
        data.put("notifications", notifications(username, false, 1, 5));
        return data;
    }

    public List<Map<String, Object>> sessions(String username, String currentToken) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT token, 'core' AS kind, NULL::varchar AS client_id, "
                        + "'NM Account' AS client_name, NULL::varchar AS scope, "
                        + "ip, user_agent, device, created_at, expires_at "
                        + "FROM access_token WHERE username = ? AND expires_at > now() "
                        + "UNION ALL "
                        + "SELECT t.token, 'oauth' AS kind, t.client_id, "
                        + "coalesce(c.client_name, t.client_id) AS client_name, t.scope, "
                        + "t.ip, t.user_agent, t.device, t.created_at, t.expires_at "
                        + "FROM oauth_access_token t LEFT JOIN oauth_client c ON c.client_id = t.client_id "
                        + "WHERE t.username = ? AND t.expires_at > now() "
                        + "ORDER BY created_at DESC",
                username, username);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String token = String.valueOf(row.get("token"));
            String kind = String.valueOf(row.get("kind"));
            DeviceInfo d = parseDevice((String) row.get("user_agent"));
            Map<String, Object> item = new LinkedHashMap<>(row);
            item.remove("token");
            item.remove("user_agent");
            item.put("sid", ("core".equals(kind) ? "c-" : "o-") + token.substring(0, 8));
            item.put("os", d.os());
            item.put("browser", d.browser());
            if (row.get("device") == null || String.valueOf(row.get("device")).isBlank()) {
                item.put("device", d.device());
            }
            item.put("current", currentToken != null && currentToken.startsWith(token.substring(0, 8)));
            out.add(item);
        }
        return out;
    }

    /** 按 sid 撤销本人会话；非法 sid 返回 false。 */
    public boolean revokeSession(String username, String sid) {
        if (sid == null || !sid.matches("^(c|o)-[0-9a-f]{8}$")) return false;
        String prefix = sid.substring(2) + "%";
        String sql = sid.startsWith("c-")
                ? "DELETE FROM access_token WHERE username = ? AND token LIKE ?"
                : "DELETE FROM oauth_access_token WHERE username = ? AND token LIKE ?";
        return jdbc.update(sql, username, prefix) > 0;
    }

    public List<Map<String, Object>> loginEvents(String username, int limit) {
        int n = Math.max(1, Math.min(50, limit));
        return jdbc.queryForList(
                "SELECT id, event_type, client_id, ip, device, os, browser, success, detail, created_at "
                        + "FROM nm_login_event WHERE username = ? ORDER BY created_at DESC, id DESC LIMIT ?",
                username, n);
    }

    public List<Map<String, Object>> authorizedApps(String username) {
        return jdbc.queryForList(
                "SELECT t.client_id, coalesce(c.client_name, t.client_id) AS client_name, "
                        + "max(t.scope) AS scope, count(*) AS active_tokens, "
                        + "max(t.created_at) AS last_authorized_at, max(t.expires_at) AS expires_at "
                        + "FROM oauth_access_token t LEFT JOIN oauth_client c ON c.client_id = t.client_id "
                        + "WHERE t.username = ? AND t.expires_at > now() "
                        + "GROUP BY t.client_id, coalesce(c.client_name, t.client_id) "
                        + "ORDER BY last_authorized_at DESC",
                username);
    }

    /** 通知分页；unreadOnly 为 true 时仅返回未读。 */
    public Map<String, Object> notifications(String username, boolean unreadOnly, int page, int size) {
        int p = Math.max(1, page);
        int s = Math.max(1, Math.min(50, size));
        String where = unreadOnly ? " AND read_at IS NULL" : "";
        Integer total = jdbc.queryForObject(
                "SELECT count(*) FROM nm_notification WHERE username = ?" + where, Integer.class, username);
        Integer unread = jdbc.queryForObject(
                "SELECT count(*) FROM nm_notification WHERE username = ? AND read_at IS NULL",
                Integer.class, username);
        int totalCount = total == null ? 0 : total;
        int pages = Math.max(1, (totalCount + s - 1) / s);
        List<Map<String, Object>> list = jdbc.queryForList(
                "SELECT id, type, title, body, source, read_at, created_at FROM nm_notification "
                        + "WHERE username = ?" + where
                        + " ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?",
                username, s, (p - 1) * s);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", list);
        out.put("total", totalCount);
        out.put("unread", unread == null ? 0 : unread);
        out.put("page", p);
        out.put("pages", pages);
        return out;
    }

    /** 标记已读；ids 为空时全部已读。 */
    public int markRead(String username, List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return jdbc.update("UPDATE nm_notification SET read_at = now() "
                    + "WHERE username = ? AND read_at IS NULL", username);
        }
        List<Long> safe = ids.stream().filter(id -> id != null && id > 0).limit(100).toList();
        if (safe.isEmpty()) return 0;
        String placeholders = String.join(",", safe.stream().map(x -> "?").toList());
        List<Object> params = new ArrayList<>();
        params.add(username);
        params.addAll(safe);
        return jdbc.update("UPDATE nm_notification SET read_at = now() "
                + "WHERE username = ? AND read_at IS NULL AND id IN (" + placeholders + ")",
                params.toArray());
    }
}
