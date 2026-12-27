package com.nm.core.pilot;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.nm.core.account.AccountController;
import com.nm.core.account.AccountService;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/**
 * 外校试点名额与邀请码注册。
 *
 * <p>试点学校不参与南模学籍号 / 借书证号校验，凭一次性邀请码注册，
 * 注册后 student_no 为空、school_id 指向所属学校，供 Ginkgo 展示学校标识。
 * 邀请码由管理员在数据库中发放，核销后即失效。</p>
 */
@RestController
public class PilotController {

    private final JdbcTemplate jdbc;
    private final AccountService accounts;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private final Map<String, Long> hits = new ConcurrentHashMap<>();

    public PilotController(JdbcTemplate jdbc, AccountService accounts) {
        this.jdbc = jdbc;
        this.accounts = accounts;
    }

    private ResponseEntity<?> requireAdmin(HttpServletRequest request) {
        String username = accounts.resolveToken(AccountController.currentToken(request));
        if (username == null) {
            return ResponseEntity.status(401).body(Map.of("error", "未登录"));
        }
        if (!"admin".equals(accounts.roleOf(username))) {
            return ResponseEntity.status(403).body(Map.of("error", "需要管理员权限"));
        }
        return null;
    }

    /** 公开：试点学校与剩余名额，不披露邀请码本身。 */
    @GetMapping("/api/pilot/info")
    public ResponseEntity<?> info() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT code, name, quota, rep_username FROM nm_school ORDER BY created_at, code");
        if (rows.isEmpty()) {
            return ResponseEntity.ok(Map.of("open", false, "schools", List.of()));
        }
        List<Map<String, Object>> schools = new java.util.ArrayList<>();
        for (Map<String, Object> row : rows) {
            int used = jdbc.queryForObject(
                    "SELECT count(*) FROM nm_invite_code WHERE school_code = ? AND used_by IS NOT NULL",
                    Integer.class, row.get("code"));
            int quota = ((Number) row.get("quota")).intValue();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", row.get("code"));
            item.put("name", row.get("name"));
            item.put("quota", quota);
            item.put("used", used);
            item.put("remaining", Math.max(0, quota - used));
            item.put("hasRep", row.get("rep_username") != null);
            schools.add(item);
        }
        return ResponseEntity.ok(Map.of("open", true, "schools", schools));
    }

    public record PilotRegisterRequest(String code, String username, String password, String realName) {
    }

    /** 凭一次性邀请码注册外校账号（事务：核销邀请码 + 创建账号 + 发放查询码）。 */
    @PostMapping("/api/pilot/register")
    @Transactional
    public ResponseEntity<?> register(@RequestBody PilotRegisterRequest req,
                                      HttpServletRequest request) {
        String ip = request.getRemoteAddr() == null ? "unknown" : request.getRemoteAddr();
        long now = Instant.now().toEpochMilli();
        long count = hits.compute(ip, (k, prev) -> prev == null || now - prev > 60_000L ? 1L : prev + 1L);
        if (count > 20) {
            return ResponseEntity.status(429).body(Map.of("success", false, "message", "请求过于频繁，请稍后再试"));
        }

        String code = req.code() == null ? "" : req.code().trim().toUpperCase();
        String username = req.username() == null ? "" : req.username().trim();
        String realName = req.realName() == null ? "" : req.realName().trim();
        String password = req.password();

        if (!username.matches("[A-Za-z0-9_]{3,32}")) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "用户名须为 3-32 位字母、数字或下划线"));
        }
        if (password == null || password.length() < 6 || password.length() > 64) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "密码长度须为 6-64 位"));
        }
        if (realName.isEmpty() || realName.length() > 32) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "请填写真实姓名"));
        }
        if (!code.matches("FF-[A-Z2-9]{8}")) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "邀请码无效或已使用"));
        }

        List<Map<String, Object>> codes = jdbc.queryForList(
                "SELECT school_code, used_by FROM nm_invite_code WHERE code = ?", code);
        if (codes.isEmpty() || codes.get(0).get("used_by") != null) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "邀请码无效或已使用"));
        }
        String schoolCode = String.valueOf(codes.get(0).get("school_code"));

        List<Map<String, Object>> schools = jdbc.queryForList(
                "SELECT name, quota, rep_username FROM nm_school WHERE code = ?", schoolCode);
        if (schools.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "邀请码无效或已使用"));
        }
        Map<String, Object> school = schools.get(0);
        int quota = ((Number) school.get("quota")).intValue();
        int used = jdbc.queryForObject(
                "SELECT count(*) FROM nm_invite_code WHERE school_code = ? AND used_by IS NOT NULL",
                Integer.class, schoolCode);
        if (used >= quota) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "该校试点名额已满"));
        }
        if (accounts.usernameExists(username)) {
            return ResponseEntity.status(409).body(Map.of("success", false, "message", "用户名已被占用，请更换一个"));
        }

        boolean isRep = username.equalsIgnoreCase(String.valueOf(school.get("rep_username") == null
                ? "" : school.get("rep_username")));
        org.springframework.jdbc.support.GeneratedKeyHolder keyHolder =
                new org.springframework.jdbc.support.GeneratedKeyHolder();
        try {
            jdbc.update(con -> {
                java.sql.PreparedStatement ps = con.prepareStatement(
                        "INSERT INTO nm_user(username, password_hash, real_name, school_id, is_rep, role) "
                                + "VALUES (?,?,?,?,?,'user')", new String[] {"id"});
                ps.setString(1, username);
                ps.setString(2, encoder.encode(password));
                ps.setString(3, realName);
                ps.setString(4, schoolCode);
                ps.setBoolean(5, isRep);
                return ps;
            }, keyHolder);
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            return ResponseEntity.status(409).body(Map.of("success", false, "message", "用户名已被占用，请更换一个"));
        }
        Number key = keyHolder.getKey();
        long userId = key == null ? -1 : key.longValue();
        if (userId < 0) {
            throw new IllegalStateException("创建用户失败");
        }
        int redeemed = jdbc.update(
                "UPDATE nm_invite_code SET used_by = ?, used_at = now() WHERE code = ? AND used_by IS NULL",
                userId, code);
        if (redeemed != 1) {
            throw new IllegalStateException("邀请码已被核销");
        }
        String applyCode = accounts.issueApplyCode(userId);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", true);
        body.put("userId", userId);
        body.put("school", school.get("name"));
        body.put("schoolCode", schoolCode);
        body.put("isRep", isRep);
        body.put("applyCode", applyCode);
        body.put("message", "注册申请已提交");
        return ResponseEntity.ok(body);
    }

    /** 管理员：试点名额与邀请码使用情况。 */
    @GetMapping("/api/admin/pilot")
    public ResponseEntity<?> adminList(HttpServletRequest request) {
        ResponseEntity<?> denied = requireAdmin(request);
        if (denied != null) {
            return denied;
        }
        List<Map<String, Object>> schools = jdbc.queryForList(
                "SELECT s.code, s.name, s.quota, s.rep_username, "
                        + "(SELECT count(*) FROM nm_invite_code i WHERE i.school_code = s.code AND i.used_by IS NOT NULL) AS used "
                        + "FROM nm_school s ORDER BY s.created_at, s.code");
        List<Map<String, Object>> codes = jdbc.queryForList(
                "SELECT i.code, i.school_code, i.used_at, i.created_at, u.username AS used_by, u.real_name "
                        + "FROM nm_invite_code i LEFT JOIN nm_user u ON u.id = i.used_by "
                        + "ORDER BY i.school_code, i.code");
        return ResponseEntity.ok(Map.of("schools", schools, "codes", codes));
    }

    public record SetRepRequest(String schoolCode, String username) {
    }

    /** 管理员：登记学校负责人（按用户名在注册时自动置位 is_rep）。 */
    @PostMapping("/api/admin/pilot/rep")
    public ResponseEntity<?> setRep(@RequestBody SetRepRequest req, HttpServletRequest request) {
        ResponseEntity<?> denied = requireAdmin(request);
        if (denied != null) {
            return denied;
        }
        String schoolCode = req.schoolCode() == null ? "" : req.schoolCode().trim();
        String username = req.username() == null ? "" : req.username().trim();
        if (!schoolCode.matches("[A-Za-z0-9_-]{1,32}")) {
            return ResponseEntity.badRequest().body(Map.of("error", "学校代码无效"));
        }
        if (!username.isEmpty() && !username.matches("[A-Za-z0-9_]{3,32}")) {
            return ResponseEntity.badRequest().body(Map.of("error", "用户名格式无效"));
        }
        if (!username.isEmpty() && !accounts.usernameExists(username)) {
            return ResponseEntity.status(404).body(Map.of("error", "该用户名尚未注册"));
        }
        jdbc.update("UPDATE nm_school SET rep_username = ? WHERE code = ?",
                username.isEmpty() ? null : username, schoolCode);
        jdbc.update("UPDATE nm_user SET is_rep = (school_id = ? AND lower(username) = lower(?))",
                schoolCode, username);
        return ResponseEntity.ok(Map.of("message", "负责人已更新"));
    }
}
