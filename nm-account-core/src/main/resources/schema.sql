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
