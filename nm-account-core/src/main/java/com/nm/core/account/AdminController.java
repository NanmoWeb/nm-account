package com.nm.core.account;

import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * 管理后台端点：仅 role=admin 的登录用户可访问，其余返回 403。
 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final AccountService accounts;

    public AdminController(AccountService accounts) {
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

    @GetMapping("/users")
    public ResponseEntity<?> users(HttpServletRequest request) {
        ResponseEntity<?> denied = requireAdmin(request);
        if (denied != null) {
            return denied;
        }
        return ResponseEntity.ok(accounts.listAccounts());
    }

    /**
     * 管理员创建账号请求。
     *
     * @param studentNo 可选：8 位学号（届数+班级+序号）；填了则参与唯一性校验
     */
    public record CreateUserRequest(String username, String password, String realName,
                                    String studentNo, String role) {
    }

    /** 管理员手动创建账号（无需邮箱/证件号）。 */
    @PostMapping("/users")
    public ResponseEntity<?> createUser(@RequestBody CreateUserRequest req,
                                        HttpServletRequest request) {
        ResponseEntity<?> denied = requireAdmin(request);
        if (denied != null) {
            return denied;
        }
        String username = req.username() == null ? "" : req.username().trim();
        String password = req.password();
        String realName = req.realName() == null ? "" : req.realName().trim();
        String studentNo = req.studentNo() == null ? "" : req.studentNo().trim();
        // 当前只开放两档：admin（管理员）| user（学生，默认）；teacher 为后续预留
        String role = "admin".equals(req.role() == null ? "" : req.role().trim()) ? "admin" : "user";

        if (!username.matches("[A-Za-z0-9_]{3,32}")) {
            return ResponseEntity.badRequest().body(Map.of("error", "用户名须为 3-32 位字母、数字或下划线"));
        }
        if (password == null || password.length() < 6 || password.length() > 64) {
            return ResponseEntity.badRequest().body(Map.of("error", "密码长度须为 6-64 位"));
        }
        if (realName.isEmpty() || realName.length() > 32) {
            return ResponseEntity.badRequest().body(Map.of("error", "请填写真实姓名"));
        }
        if (accounts.usernameExists(username)) {
            return ResponseEntity.status(409).body(Map.of("error", "用户名已存在"));
        }
        // 学号：8 位（届数4 + 班级2 + 序号2），可选；填了才参与唯一性校验
        if (!studentNo.isEmpty() && !studentNo.matches("\\d{8}")) {
            return ResponseEntity.badRequest().body(Map.of("error", "学号需为 8 位数字（届数+班级+序号）"));
        }
        if (!studentNo.isEmpty()) {
            if (accounts.identityExists(realName, studentNo)) {
                return ResponseEntity.status(409).body(Map.of("error", "该姓名与学号已存在，不能重复创建"));
            }
            if (accounts.studentNoExists(studentNo)) {
                return ResponseEntity.status(409).body(Map.of("error", "该学号已被其他姓名的账号占用"));
            }
        }

        long id;
        try {
            id = accounts.createUser(username, password, realName, studentNo, role);
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            // 并发兜底：用户名/学号唯一索引冲突
            return ResponseEntity.status(409).body(Map.of("error", "用户名或学号已存在"));
        }
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("id", id);
        body.put("username", username);
        body.put("role", role);
        if (!studentNo.isEmpty()) {
            body.put("studentNo", studentNo);
        }
        body.put("message", "账号创建成功");
        return ResponseEntity.status(201).body(body);
    }

    @DeleteMapping("/users/{id}")
    public ResponseEntity<?> deleteUser(@PathVariable("id") long id, HttpServletRequest request) {
        ResponseEntity<?> denied = requireAdmin(request);
        if (denied != null) {
            return denied;
        }
        if ("admin".equals(accounts.roleOf(
                accounts.resolveToken(AccountController.currentToken(request))))
                && id == 1L) {
            return ResponseEntity.status(400).body(Map.of("error", "不能删除初始管理员"));
        }
        accounts.deleteUser(id);
        return ResponseEntity.ok(Map.of("message", "已删除用户 #" + id));
    }

    /* ---------- 系统配置（通用键值，供插件与后台使用） ---------- */

    @GetMapping("/settings")
    public ResponseEntity<?> getSettings(HttpServletRequest request) {
        ResponseEntity<?> denied = requireAdmin(request);
        if (denied != null) {
            return denied;
        }
        return ResponseEntity.ok(accounts.getSettings());
    }

    @PutMapping("/settings")
    public ResponseEntity<?> saveSettings(@RequestBody Map<String, String> settings,
                                          HttpServletRequest request) {
        ResponseEntity<?> denied = requireAdmin(request);
        if (denied != null) {
            return denied;
        }
        if (settings == null || settings.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "配置为空"));
        }
        for (String k : settings.keySet()) {
            if (k == null || !k.matches("[A-Za-z0-9._-]{1,64}")) {
                return ResponseEntity.badRequest().body(Map.of("error", "非法的配置键: " + k));
            }
        }
        accounts.saveSettings(settings);
        return ResponseEntity.ok(Map.of("message", "配置已保存", "settings", accounts.getSettings()));
    }
}
