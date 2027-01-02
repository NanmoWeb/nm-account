-- NM Account 数据库结构（PostgreSQL）
-- 核心表由宿主管理；oauth_* 表属于 oauth 插件领域，建表统一放在此处便于一键初始化

CREATE TABLE IF NOT EXISTS nm_user (
    id            BIGSERIAL PRIMARY KEY,
    username      VARCHAR(64)  NOT NULL UNIQUE,
    password_hash VARCHAR(100) NOT NULL,
    email         VARCHAR(128),
    real_name     VARCHAR(64),            -- 真实姓名
    card_type     VARCHAR(16),            -- 证件类型：library(借书证号) | student(学生证号)
    card_number   VARCHAR(32),            -- 证件号（借书证号：4位届数+2位班级+2位学号+1位校验码）
    role          VARCHAR(16)  NOT NULL DEFAULT 'user',  -- user | admin
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- 兼容已有部署：旧表自动补列（幂等）
ALTER TABLE nm_user ADD COLUMN IF NOT EXISTS real_name   VARCHAR(64);
ALTER TABLE nm_user ADD COLUMN IF NOT EXISTS card_type   VARCHAR(16);
ALTER TABLE nm_user ADD COLUMN IF NOT EXISTS card_number VARCHAR(32);
-- 注册申请查询码（凭码自助查询审核状态；唯一，空值不参与索引）
ALTER TABLE nm_user ADD COLUMN IF NOT EXISTS apply_code  VARCHAR(32);
CREATE UNIQUE INDEX IF NOT EXISTS uq_nm_user_apply_code
    ON nm_user(apply_code) WHERE apply_code IS NOT NULL;

-- 同一证件号仅可注册一次（部分唯一索引，幂等）
CREATE UNIQUE INDEX IF NOT EXISTS uq_nm_user_card_number
    ON nm_user(card_number) WHERE card_number IS NOT NULL;

-- 通用键值配置表（插件与后台共享，如 Turnstile 的 sitekey/secret）
CREATE TABLE IF NOT EXISTS nm_setting (
    setting_key   VARCHAR(64)  PRIMARY KEY,
    setting_value TEXT
);

-- 登录令牌（核心侧会话）
CREATE TABLE IF NOT EXISTS access_token (
    token     VARCHAR(64) PRIMARY KEY,
    username  VARCHAR(64) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL
);

-- ===== OAuth 插件领域 =====
CREATE TABLE IF NOT EXISTS oauth_client (
    client_id     VARCHAR(64)  PRIMARY KEY,
    client_secret VARCHAR(128) NOT NULL,
    redirect_uri  VARCHAR(256) NOT NULL,
    client_name   VARCHAR(128)
);

-- 授权码（authorization code 流程）
CREATE TABLE IF NOT EXISTS oauth_code (
    code        VARCHAR(64) PRIMARY KEY,
    client_id   VARCHAR(64) NOT NULL,
    username    VARCHAR(64) NOT NULL,
    redirect_uri VARCHAR(256) NOT NULL,
    expires_at  TIMESTAMPTZ NOT NULL
);

-- OAuth 访问令牌
CREATE TABLE IF NOT EXISTS oauth_access_token (
    token      VARCHAR(64) PRIMARY KEY,
    username   VARCHAR(64) NOT NULL,
    client_id  VARCHAR(64) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL
);

-- ===== PKCE / OIDC 扩展（幂等补列，兼容既有部署）=====
-- client_type：confidential（有 secret，默认）| public（无 secret，必须走 PKCE）
ALTER TABLE oauth_client ADD COLUMN IF NOT EXISTS client_type VARCHAR(16) NOT NULL DEFAULT 'confidential';

-- 授权码：记录 PKCE 挑战、授权范围与 nonce，换取令牌时校验
ALTER TABLE oauth_code ADD COLUMN IF NOT EXISTS code_challenge        VARCHAR(128);
ALTER TABLE oauth_code ADD COLUMN IF NOT EXISTS code_challenge_method VARCHAR(16);
ALTER TABLE oauth_code ADD COLUMN IF NOT EXISTS scope                 VARCHAR(128);
ALTER TABLE oauth_code ADD COLUMN IF NOT EXISTS nonce                 VARCHAR(128);

-- 访问令牌：记录授予的 scope（含 openid 时令牌端点返回 id_token）
ALTER TABLE oauth_access_token ADD COLUMN IF NOT EXISTS scope VARCHAR(128);

-- OIDC 签名密钥（RS256）。私钥以 SecretCipher 加密后入库，随数据库备份保留
CREATE TABLE IF NOT EXISTS oauth_signing_key (
    kid         VARCHAR(64) PRIMARY KEY,
    private_key TEXT        NOT NULL,
    public_key  TEXT        NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- ===== 学籍号注册（2026-11 新增）=====
-- student_no：由学籍号派生的 8 位学号（届数4 + 班级2 + 班内序号2，即借书证号去掉校验位）
-- 作为学生的业务主键（唯一），id 仍作代理主键供 JWT sub 等场景使用
ALTER TABLE nm_user ADD COLUMN IF NOT EXISTS student_no VARCHAR(16);
ALTER TABLE nm_user ADD COLUMN IF NOT EXISTS gender     VARCHAR(8);
CREATE UNIQUE INDEX IF NOT EXISTS uq_nm_user_student_no
    ON nm_user(student_no) WHERE student_no IS NOT NULL;

-- 班级花名册：用于校验学籍号末四位是否落在该班该性别的人数范围内
-- 号段固定：01–50 为女生（female_count 人）、51–99 为男生（male_count 人）
-- 注：下面的种子值来自原始花名册（第一段人数写在 male_count 列），
--     DatabaseInitializer 的一次性迁移会把两列交换成当前口径（标记位见该类常量）。
CREATE TABLE IF NOT EXISTS nm_class_roster (
    grade_year   SMALLINT NOT NULL,   -- 级数（如 2026），借书证届数 = 级数 + 3
    class_no     SMALLINT NOT NULL,
    male_count   SMALLINT NOT NULL,
    female_count SMALLINT NOT NULL,
    PRIMARY KEY (grade_year, class_no)
);

INSERT INTO nm_class_roster(grade_year, class_no, male_count, female_count) VALUES
    (2026, 1, 23, 36),
    (2026, 2, 20, 29),
    (2026, 3, 22, 21),
    (2026, 4, 22, 26),
    (2026, 5, 21, 27),
    (2026, 6, 22, 26),
    (2026, 7, 16, 32),
    (2026, 8, 14, 34),
    (2026, 9, 15, 33),
    (2026, 10, 16, 32)
ON CONFLICT (grade_year, class_no) DO NOTHING;

-- ===== 外校试点插件领域（pilot 插件）=====
-- 外校用户不以学号锚定，改用一次性邀请码绑定学校；student_no 保持为空。
-- 表结构由宿主 schema 统一初始化，业务路由由 pilot 插件提供（未装插件则仅保留表）。
CREATE TABLE IF NOT EXISTS nm_school (
    code         VARCHAR(32) PRIMARY KEY,   -- 学校代码，如 fdfz
    name         VARCHAR(64) NOT NULL,      -- 展示名称，如 复旦附中
    quota        INTEGER     NOT NULL DEFAULT 10,
    rep_username VARCHAR(64),               -- 该校负责人用户名（如 Tigercrl）
    prefix       VARCHAR(2),                -- 该校邀请码前缀（两位大写字母，如 FF）
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 试点多校扩展（2027-01）：补邀请码前缀列，历史复旦附中沿用 FF
ALTER TABLE nm_school ADD COLUMN IF NOT EXISTS prefix VARCHAR(2);
UPDATE nm_school SET prefix = 'FF' WHERE code = 'fdfz' AND prefix IS NULL;

CREATE TABLE IF NOT EXISTS nm_invite_code (
    code        VARCHAR(32) PRIMARY KEY,    -- 一次性邀请码，如 FF-XXXXXXXX
    school_code VARCHAR(32) NOT NULL REFERENCES nm_school(code),
    used_by     BIGINT REFERENCES nm_user(id),
    used_at     TIMESTAMPTZ,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_nm_invite_code_school ON nm_invite_code(school_code);

ALTER TABLE nm_user ADD COLUMN IF NOT EXISTS school_id VARCHAR(32);
ALTER TABLE nm_user ADD COLUMN IF NOT EXISTS is_rep    BOOLEAN NOT NULL DEFAULT false;

-- ===== 登录记录与安全通知（2027-01）=====
-- 登录事件：核心密码登录、OAuth 授权换令牌、失败尝试均留痕，供用户自查异常
CREATE TABLE IF NOT EXISTS nm_login_event (
    id          BIGSERIAL PRIMARY KEY,
    username    VARCHAR(64)  NOT NULL,
    event_type  VARCHAR(24)  NOT NULL,   -- login | oauth | failed
    client_id   VARCHAR(64),             -- OAuth 客户端 ID
    ip          VARCHAR(64),
    user_agent  VARCHAR(512),
    device      VARCHAR(64),
    os          VARCHAR(64),
    browser     VARCHAR(64),
    success     BOOLEAN      NOT NULL DEFAULT true,
    detail      VARCHAR(256),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_nm_login_event_user_time
    ON nm_login_event(username, created_at DESC);

-- 通知中心：登录提醒与安全事件，按日期分组展示
CREATE TABLE IF NOT EXISTS nm_notification (
    id         BIGSERIAL PRIMARY KEY,
    username   VARCHAR(64)  NOT NULL,
    type       VARCHAR(32)  NOT NULL,    -- login_alert | security
    title      VARCHAR(128) NOT NULL,
    body       TEXT,
    source     VARCHAR(128),
    read_at    TIMESTAMPTZ,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_nm_notification_user_time
    ON nm_notification(username, created_at DESC);

-- 会话令牌补齐设备与 IP 元数据（幂等，兼容已有行）
ALTER TABLE access_token ADD COLUMN IF NOT EXISTS ip         VARCHAR(64);
ALTER TABLE access_token ADD COLUMN IF NOT EXISTS user_agent VARCHAR(512);
ALTER TABLE access_token ADD COLUMN IF NOT EXISTS device     VARCHAR(64);
ALTER TABLE access_token ADD COLUMN IF NOT EXISTS created_at TIMESTAMPTZ NOT NULL DEFAULT now();

ALTER TABLE oauth_access_token ADD COLUMN IF NOT EXISTS ip         VARCHAR(64);
ALTER TABLE oauth_access_token ADD COLUMN IF NOT EXISTS user_agent VARCHAR(512);
ALTER TABLE oauth_access_token ADD COLUMN IF NOT EXISTS device     VARCHAR(64);
ALTER TABLE oauth_access_token ADD COLUMN IF NOT EXISTS created_at TIMESTAMPTZ NOT NULL DEFAULT now();
