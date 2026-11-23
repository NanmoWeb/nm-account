# NM Account

模块化、可插件扩展的账户管理系统，同时作为 **OAuth 2.0 授权服务器（SSO 身份提供方）** 使用。

- 后端：Java 17 + Spring Boot 3.5.16（Spring MVC 函数式路由）+ PostgreSQL
- 前端：原生 HTML/CSS/JS 静态页面（无构建链），由核心模块直接托管
- 特征：业务能力以插件形式装配，核心只保留账户与会话；OAuth、注册、人机验证均为可拆卸插件

```
账号站（宿主 + 插件契约）  ← 本仓库
插件实现                    → https://github.com/NanmoWeb/nm-account-plugins
Halo 注册门禁插件            → https://github.com/NanmoWeb/halo-plugin-oauth-register
```

---

## 目录

- [功能特性](#功能特性)
- [架构](#架构)
- [模块划分](#模块划分)
- [插件机制](#插件机制)
- [快速开始](#快速开始)
- [配置项](#配置项)
- [数据模型](#数据模型)
- [HTTP 接口](#http-接口)
- [注册流程](#注册流程)
- [SSO / OAuth 接入](#sso--oauth-接入)
- [安全设计](#安全设计)
- [部署](#部署)
- [开发与 CI](#开发与-ci)
- [目录结构](#目录结构)

---

## 功能特性

**账户与会话**

- 用户名 + 密码登录，BCrypt 散列存储；会话同时支持 `HttpOnly Cookie` 与 `Authorization: Bearer`
- 个人中心自助改密；管理员可创建/删除账号
- 注册要求真实姓名 + 证件号（借书证号含校验位规则），支持查重
- 登录失败限流（同 IP + 用户名维度，阈值/锁定时长可在管理后台配置，默认 5 次锁定 15 分钟）

**OAuth 2.0 授权服务器**

- 授权码模式全流程：`/oauth/authorize` → `/oauth/token` → `/oauth/userinfo`
- **PKCE**（`S256`/`plain`）：公共客户端（SPA/移动端）强制使用，机密客户端可选
- **OIDC**：`/.well-known/openid-configuration`、`/.well-known/jwks.json`、RS256 `id_token`
- Google 风格双栏授权确认页，客户端名可从目标站点 RSS 动态读取
- 支持多回调地址（逗号分隔白名单），回调严格精确匹配
- 错误统一渲染为可读的 HTML 错误页，而非裸 JSON

**插件与运营**

- Java SPI + 独立 jar（`plugins/` 目录）装载，插件可单独打包、单独升级
- 管理后台：用户管理、插件清单、Turnstile 站点密钥配置
- Cloudflare Turnstile 人机验证以插件形式接入注册前置守卫

---

## 架构

```
                    浏览器 / 第三方应用
                           │ HTTPS
┌──────────────────────────▼───────────────────────────┐
│  nm-core（宿主进程，单个 fat jar）                      │
│                                                      │
│  · 账户业务  /api/login /api/me /api/admin/**         │
│  · 会话与令牌  access_token 表、Cookie nm_token        │
│  · 插件加载   PluginManager（URLClassLoader + SPI）    │
│  · 路由汇总   PluginRouteConfiguration → RouterFunction│
│  · 静态页面   classpath:/static/**                     │
└───────┬──────────────────────────────────────────────┘
        │ 统一契约 com.nm.plugin.api（编译期 provided）
┌───────▼───────┬───────────────┬──────────────────────┐
│ oauth-server  │ register      │ turnstile            │
│ /oauth/**     │ 注册实现       │ 注册前置守卫          │
└───────────────┴───────────────┴──────────────────────┘
        │
┌───────▼──────────────────────────────────────────────┐
│ PostgreSQL                                            │
│ nm_user · access_token · nm_setting                   │
│ oauth_client · oauth_code · oauth_access_token        │
└──────────────────────────────────────────────────────┘
```

关键设计：**插件不依赖核心，核心也不依赖插件实现**。核心打包时以 `provided` + `spring-boot-maven-plugin` 的
`excludes` 把插件排除在 fat jar 之外，运行期从 `plugins/` 目录装载，因此「卸载插件 = 删掉 jar」。

---

## 模块划分

| 模块 | 职责 | 明确不负责 |
|---|---|---|
| `nm-account-plugin-api` | 纯契约层：`Plugin` 生命周期、`PluginContext` 门面、`RegistrationHandler` / `RegistrationGuard` 扩展点、`SecretCipher` | 任何业务实现 |
| `nm-account-core` | 账户与会话、管理员接口、插件装载与路由汇总、静态页面、建表与初始化 | OAuth 协议、注册业务、人机验证 |
| `nm-account-plugin-oauth` | OAuth 2.0 授权码流程、PKCE、OIDC（发现文档 / JWKS / id_token）与授权确认页，自持 `oauth_*` 表 | 用户凭据存储（复用核心 `nm_user` 与会话） |
| `nm-account-plugin-register` | `RegistrationHandler` 实现：借书证号校验、查重、落库 | 人机验证（由守卫插件负责） |
| `nm-account-plugin-turnstile` | `RegistrationGuard` 实现：调用 Cloudflare siteverify 校验 token | 账号创建 |

依赖方向：`core → plugin-api ← 各插件`；插件之间零依赖。

---

## 插件机制

**三要素**

1. **`Plugin`**：`id() / name() / version() / init(ctx)`，插件唯一入口。
2. **`PluginContext`**：插件访问宿主的唯一通道
   - `getDataSource()` 共享数据源
   - `registerRoute(pattern, method, handler)` 注册函数式路由，不接触 Spring 容器
   - `registerExtension(type, impl)` / `getExtension(type)` 扩展点登记与查询
   - `registerGuard(guard)` 注册前置守卫（按注册顺序串行执行）
   - `getSecretCipher()` 敏感配置加解密（插件拿不到密钥）
   - `getConfig()` 读取 `plugins.<id>.*` 配置
3. **扩展点**：核心定义「插座」（如 `RegistrationHandler`），插件提供「插头」。`POST /api/register`
   每次请求时向 `PluginManager` 查扩展实现，未安装注册插件时返回 `503`。

**装载流程**（`PluginManager.loadAll()`，启动期一次性完成）

1. 扫描 `plugins/*.jar`（可用 `PLUGIN_DIR` 或 `plugin.dir` 覆盖），以宿主 ClassLoader 为父构建
   一个 `URLClassLoader`；
2. 用 `ServiceLoader` 读取 `META-INF/services/com.nm.plugin.api.Plugin` 声明的实现；
3. 每个插件 `init()` 时登记路由、扩展点、守卫；
4. `PluginRouteConfiguration` 把所有路由汇总成单个 `RouterFunction` Bean 挂进 Spring MVC；
5. `plugins/` 目录不存在或为空时，回退扫描 classpath（便于 IDE 内直接运行）。

**边界与限制**

- 插件在**启动期**装载，不支持运行时热插拔；新增插件需重启进程（保持实现简单的有意选择）。
- 插件以同一个 `URLClassLoader` 加载，彼此共享类空间，因此插件间不能出现同名类冲突。
- 能写 `plugins/` 目录即可执行代码 —— 部署时该目录应属主为应用用户、权限 `700`。
- 插件接口发生变更时，需同步重新编译所有插件（本例 `PluginContext` 新增 `getSecretCipher()` 即属此类）。

---

## 快速开始

### 方式一：Docker Compose（含数据库）

```bash
docker compose up -d --build
# 访问 http://localhost:8080
```

首次启动且 `nm_user` 为空时会创建管理员：

- 设置了 `INIT_ADMIN_PASSWORD` → 用该密码；
- 未设置 → 生成 16 位随机密码，**以 WARN 横幅打印在容器日志里**（`docker compose logs app | grep 密码`）。

### 方式二：本地 Maven

```bash
createdb nm_account

mvn -DskipTests package

DB_HOST=localhost DB_PORT=5432 DB_NAME=nm_account \
DB_USER=nm DB_PASSWORD=你的密码 \
INIT_ADMIN_PASSWORD='一个强密码' \
java -jar nm-account-core/target/nm-core-1.0.0-SNAPSHOT.jar
```

启动后 `http://localhost:8080`。`schema.sql` 与 `data.sql` 在启动时幂等执行（建表 + 演示 OAuth 客户端），
**不包含任何账号**。

> 插件模块以 `provided` 参与编译，`mvn package` 会同时产出
> `nm-account-plugin-*/target/nm-plugin-*.jar`，把它们放到 `plugins/` 下即可启用对应能力。

---

## 配置项

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `DB_HOST` / `DB_PORT` / `DB_NAME` | `localhost` / `5432` / `nm_account` | PostgreSQL 连接 |
| `DB_USER` / `DB_PASSWORD` | `postgres` / `postgres` | 仅作本地默认，生产必须覆盖 |
| `INIT_ADMIN_USER` | `admin` | 空库引导的管理员账号名 |
| `INIT_ADMIN_PASSWORD` | 空 | 空库引导密码；为空则随机生成并打印日志 |
| `APP_SECRET` | 空 | 配置加密主密钥（优先于密钥文件） |
| `APP_DATA_DIR` | `./data` | 密钥文件目录 |
| `app.secret-key-file` | `${APP_DATA_DIR}/secret.key` | AES 密钥文件，首次启动自动生成（600 权限） |
| `COOKIE_SECURE` | `true` | 会话 Cookie 的 `Secure`；本地 http 调试可设 `false` |
| `PLUGIN_DIR` / `plugin.dir` | `plugins` | 插件 jar 目录 |

> ⚠️ `data/secret.key` 是 Turnstile secret 等密文的解密密钥，**必须随备份保留**。
> 丢失或更换 `APP_SECRET` 会导致历史密文无法解密，需在管理后台重新保存相关配置。

---

## 数据模型

| 表 | 用途 | 关键约束 |
|---|---|---|
| `nm_user` | 账号 | `username` 唯一；`uq_nm_user_card_number` 保证证件号唯一（大小写归一后查重） |
| `access_token` | 账号站会话令牌 | 7 天过期，登出即删 |
| `nm_setting` | 通用键值配置（Turnstile sitekey/secret 等） | `*.secret` 以 AES-GCM 密文存储 |
| `oauth_client` | OAuth 客户端登记 | `client_secret` 存 BCrypt 散列；`redirect_uri` 支持逗号分隔多地址 |
| `oauth_code` | 一次性授权码 | 10 分钟有效；同时保存 PKCE challenge、scope、nonce |
| `oauth_access_token` | OAuth 访问令牌 | 有效期由 `plugins.oauth-server.token-ttl-hours` 决定（默认 2 小时）；记录授予的 scope |
| `oauth_signing_key` | OIDC 签名密钥 | RSA 2048，私钥 AES-GCM 加密入库，`kid` 用于 JWKS |

---

## HTTP 接口

### 核心

| 方法 | 路径 | 鉴权 | 说明 |
|---|---|---|---|
| `POST` | `/api/login` | 公开 | 登录；写 `nm_token` Cookie 并返回 Bearer token；失败 5 次后 `429` |
| `POST` | `/api/logout` | 会话 | 退出并清除 Cookie |
| `GET` | `/api/me` | 会话 | 当前用户资料 |
| `POST` | `/api/me/password` | 会话 | 自助改密（校验旧密码，新密码 6–64 位） |
| `POST` | `/api/register` | 公开 | 委托注册插件；依次执行守卫链；未装插件返回 `503` |
| `GET` | `/api/plugins` | 公开 | 已加载插件清单 |
| `GET` | `/api/admin/users` | admin | 用户列表 |
| `POST` | `/api/admin/users` | admin | 手动创建账号 |
| `DELETE` | `/api/admin/users/{id}` | admin | 删除账号 |
| `GET` / `PUT` | `/api/admin/settings` | admin | 读取/保存站点配置（`*.secret` 自动加解密） |

### OAuth 2.0（oauth-server 插件）

| 方法 | 路径 | 说明 |
|---|---|---|
| `GET` | `/oauth/authorize` | 授权端点；未登录 307 跳登录页，已登录渲染确认页 |
| `POST` | `/oauth/authorize` | 确认页提交（`action=approve/deny`）；成功后 303 回跳带回 `code` |
| `POST` | `/oauth/token` | `grant_type=authorization_code` 换取访问令牌 |
| `GET` | `/oauth/userinfo` | `Authorization: Bearer <token>` 换取用户信息（含 `sub`） |
| `GET` | `/.well-known/openid-configuration` | OIDC 发现文档（端点、算法、scope） |
| `GET` | `/.well-known/jwks.json` | RS256 公钥集，供客户端验签 `id_token` |

### 其他

| 方法 | 路径 | 说明 |
|---|---|---|
| `GET` | `/api/turnstile/sitekey` | 返回 `{enabled, sitekey}`，供注册页渲染组件；secret 永不下发 |

### 页面

| 路径 | 说明 |
|---|---|
| `/` | 首页 |
| `/login.html` | 登录（支持 `?redirect=` 回跳） |
| `/register.html` | 注册 |
| `/profile.html` | 个人中心 |
| `/admin.html` | 管理后台（需 admin） |
| `/oauth/callback.html` | OAuth 演示客户端回调页 |

---

## 注册流程

`POST /api/register` 的执行顺序：

1. **守卫链**（`RegistrationGuard`，按插件注册顺序）：`turnstile` 校验人机验证 token；
   未配置 sitekey/secret 时自动放行。
2. **注册实现**（`RegistrationHandler`，`register` 插件 v1.2.0）：
   - 用户名 3–32 位 `[A-Za-z0-9_]`，真实姓名 1–32 字符；
   - 证件类型：学生证号（暂未开放，直接提示）、借书证号（9 位纯数字，含校验位）；
   - 借书证号规则：前 4 位届数（当前仅 `2029`），第 9 位为加权校验位
     `(2 + 8·d5 + 9·d6 + 8·d7 + 9·d8 + gd) % 10`；
   - 证件号与用户名均做查重，命中即拒绝（并发下由唯一索引兜底，捕获 `DuplicateKeyException`）。
3. 通过后写入 `nm_user`（BCrypt），返回成功；默认角色 `user`。

---

## SSO / OAuth 接入

账号站是 **OAuth 2.0 授权服务器**，第三方系统作为客户端接入即可实现「用账号站账号登录」。
完整接入步骤、端点契约、时序、排错表见 **[docs/SSO.md](docs/SSO.md)**。

能力边界（接入前必读）：

- 仅支持 **授权码模式**（`authorization_code`）；**不支持** refresh token、client credentials、动态客户端注册。
- **PKCE**（`S256`/`plain`）已支持；`client_type=public` 的客户端强制使用。
- **OIDC** 支持发现文档、JWKS 与 RS256 `id_token`；`scope` 可取 `openid profile email read`。
- `userinfo` 返回 `sub / id / username / email / real_name`。
- 无单点登出（SLO）协议；账号站登出不影响已签发的访问令牌。
- 客户端需在 `oauth_client` 表登记，`client_secret` 以 BCrypt 存储（**不可逆，需保存明文备查**）。

---

## 安全设计

| 面向 | 措施 |
|---|---|
| 口令 | BCrypt（cost 10）；改密校验旧密码；登录失败限流 |
| 会话 | `HttpOnly` + `Secure` + `SameSite=Lax`，7 天；`Authorization: Bearer` 等价可用 |
| SQL | 全部参数化，无字符串拼接 |
| OAuth | `redirect_uri` 逗号白名单**精确匹配**；授权码一次性 10 分钟；`state` 原样回传 |
| 客户端密钥 | `client_secret` 存 BCrypt；比较用 `matches()` |
| 敏感配置 | `*.secret` 以 AES-256-GCM 加密入库（`APP_SECRET` 或密钥文件） |
| 响应头 | CSP、`X-Frame-Options: DENY`、`nosniff`、`Referrer-Policy`、`Permissions-Policy`（HSTS 由反向代理下发，应用不参与） |
| 权限 | `admin` 角色校验；登录/注册接口公开但受限流与守卫保护 |

已知待办：默认管理员口令需在首次登录后修改；单实例限流为内存实现（多实例需换 Redis）。
完整审计结论与修复记录见 [SECURITY-AUDIT.md](SECURITY-AUDIT.md)。

---

## 部署

```bash
# 构建镜像（多阶段：Maven 构建 → JRE 运行）
docker build -t nm-account:latest .

# 或使用 compose（自带 PostgreSQL）
docker compose up -d
```

要点：

- 容器工作目录 `/app`，密钥文件落在 `/app/data`，**该目录需挂载持久卷**。
- 反向代理必须透传 `X-Forwarded-Proto`、`X-Forwarded-Host`；Cloudflare 场景下限流会优先取
  `CF-Connecting-IP`。否则 Cookie `Secure` 判定与限流维度都会出错；HSTS 也由该层负责下发。
- 升级插件 = 替换 `plugins/*.jar` 后重启；核心升级 = 替换 fat jar。
- 详细排错手册（数据库连接、OAuth 回调 500、静态资源缓存等坑位）见 [DEPLOY.md](DEPLOY.md)。

---

## 开发与 CI

```bash
mvn -DskipTests package                       # 全模块构建
mvn -pl nm-account-core -am test              # 单模块测试
```

GitHub Actions（`.github/workflows/ci.yml`）：

| Job | 内容 |
|---|---|
| `账号站构建 · Maven / JDK 17` | 编译打包宿主与契约模块，产出 core jar artifact |
| `依赖漏洞扫描 · OSV` | 解析 fat jar 内 37 个依赖并比对 OSV 数据库，`HIGH` 及以上阻断 |

Halo 插件的 Gradle 构建已随之迁移，CI 位于独立仓库。

本地手工跑漏洞扫描：

```bash
python3 scripts/osv_scan.py --jar nm-account-core/target/nm-core-1.0.0-SNAPSHOT.jar --fail-on HIGH
```

豁免必须登记在 `.osv-allowlist.json`，并写明「为何不可达 + 何时失效」。

---

## 目录结构

```
nm-account/                      # 宿主仓库（账户站）
├── pom.xml                      # 父 POM：Spring Boot BOM + 版本覆盖
├── nm-account-plugin-api/       # 契约层（Plugin / PluginContext / 扩展点 / SecretCipher）
├── nm-account-core/             # 宿主：账户、会话、管理后台、插件装载、静态页面
├── docs/SSO.md                  # SSO 接入配置说明（含 PKCE / OIDC）
├── scripts/osv_scan.py          # 依赖漏洞扫描
├── .github/workflows/ci.yml     # CI
├── SECURITY-AUDIT.md            # 安全审计报告
├── DEPLOY.md                    # 部署与排错手册
├── Dockerfile / docker-compose.yml
└── data/                        # 运行时生成：配置加密密钥（不入库）
```

**相关仓库**

- 插件集合（OAuth / 注册 / Turnstile + SDK）：<https://github.com/NanmoWeb/nm-account-plugins>
- Halo 注册门禁插件：<https://github.com/NanmoWeb/halo-plugin-oauth-register>
  （OAuth 强制验证、账户对照表、控制台「工具」管理页；独立构建、独立发版）
