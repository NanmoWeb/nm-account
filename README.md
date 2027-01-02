# NM Account

模块化、可插件扩展的账户管理系统，同时作为 **OAuth 2.0 授权服务器（SSO 身份提供方）** 使用。

- 后端：Java 17 + Spring Boot 4.2.1（Spring Framework 7.1 / Spring MVC 函数式路由 / Jackson 3）+ PostgreSQL
- 前端：原生 HTML/CSS/JS 静态页面（无构建链），由核心模块直接托管
- 特征：业务能力以插件形式装配，核心只保留账户与会话；OAuth、注册、人机验证、外校试点均为可拆卸插件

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
- [前端实现](#前端实现)
- [HTTP 接口](#http-接口)
- [注册流程](#注册流程)
- [SSO / OAuth 接入](#sso--oauth-接入)
- [安全设计](#安全设计)
- [部署](#部署)
- [开发与 CI](#开发与-ci)
- [目录结构](#目录结构)
- [接手指南](#接手指南)
- [开源协议](#开源协议)

---

## 功能特性

**账户与会话**

- 用户名 + 密码登录，BCrypt 散列存储；会话同时支持 `HttpOnly Cookie` 与 `Authorization: Bearer`
- 个人中心自助改密；管理员可创建/删除账号
- 注册要求真实姓名 + 证件号（借书证号含校验位规则），支持查重
- 登录失败限流（同 IP + 用户名维度，阈值/锁定时长可在管理后台配置，默认 5 次锁定 15 分钟）
- 注册成功后发放**申请查询码**（`NM-XXXXXXXX`），可在 `/status` 自助查询受理与审核状态（同 IP 每分钟 30 次）
- 页面同时提供干净地址（`/login`、`/register`、`/admin`、`/profile`、`/pilot`、`/status`），旧的 `*.html` 地址仍可用

**OAuth 2.0 授权服务器**

- 授权码模式全流程：`/oauth/authorize` → `/oauth/token` → `/oauth/userinfo`
- **PKCE**（`S256`/`plain`）：公共客户端（SPA/移动端）强制使用，机密客户端可选
- **OIDC**：`/.well-known/openid-configuration`、`/.well-known/jwks.json`、RS256 `id_token`
- Google 风格双栏授权确认页，客户端名可从目标站点 RSS 动态读取
- 支持多回调地址（逗号分隔白名单），回调严格精确匹配
- 错误统一渲染为可读的 HTML 错误页，而非裸 JSON

**插件与运营**

- Java SPI + 独立 jar（`plugins/` 目录）装载，插件可单独打包、单独升级；**单个插件初始化失败只会被跳过**
  （宿主照常启动，`GET /api/plugins` 中标记为 `failed`，详情见启动日志）
- 管理后台：用户管理（**所有列可勾选显示/隐藏**，创建账号可填学号）、插件清单、**OAuth 应用管理**、
  **人机验证配置**（Turnstile / Cap 可切换）、**外校试点名额**、登录失败限流
- Cloudflare Turnstile 人机验证以插件形式接入注册前置守卫
- 外校试点（`pilot` 插件）：多校名额管理（后台建校/调名额/批量发码/作废）、一次性邀请码注册、负责人设置与 `/pilot` 自助面板，校外用户凭 `school_id` / `is_rep` 接入 Ginkgo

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
┌───────▼───────┬───────────────┬──────────────┬───────┐
│ oauth-server  │ register      │ captcha      │ pilot │
│ /oauth/**     │ 注册实现       │ 注册守卫(人机) │ 外校试点│
└───────────────┴───────────────┴──────────────┴───────┘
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
| `nm-account-plugin-api` | 纯契约层：`Plugin` 生命周期、`PluginContext` 门面、`RegistrationHandler` / `RegistrationGuard` / `SessionAuth` / `AccountProvisioner` 扩展点、`SecretCipher` | 任何业务实现 |
| `nm-account-core` | 账户与会话、管理员接口、插件装载与路由汇总、宿主能力实现（`HostCapabilities`）、静态页面、建表与初始化 | OAuth 协议、注册业务、人机验证、外校试点 |
| `oauth-server`（插件仓库） | OAuth 2.0 授权码流程、PKCE、OIDC（发现文档 / JWKS / id_token）与授权确认页，自持 `oauth_*` 表 | 用户凭据存储（复用核心 `nm_user` 与会话） |
| `register`（插件仓库） | `RegistrationHandler` 实现：学籍号（后六位）/ 借书证号校验、派生学号、查重、落库 | 人机验证（由守卫插件负责） |
| `captcha`（插件仓库） | `RegistrationGuard` 实现：**人机验证**（Turnstile / Cap 双提供商，按 `captcha.provider` 切换） | 账号创建 |
| `pilot`（插件仓库） | 外校试点：学校名额、一次性邀请码注册、负责人设置与管理端接口；建号与会话通过 `AccountProvisioner` / `SessionAuth` 复用宿主 | 密码哈希、会话存储、学号体系 |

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
   反方向的宿主能力同样走扩展点：核心在装载插件前登记 `SessionAuth`（会话鉴权）与
   `AccountProvisioner`（查重 / 建号 / 查询码），插件通过 `getExtension(...)` 取用。

**装载流程**（`PluginManager.loadAll()`，启动期一次性完成）

1. 扫描 `plugins/*.jar`（可用 `PLUGIN_DIR` 或 `plugin.dir` 覆盖），以宿主 ClassLoader 为父构建
   一个 `URLClassLoader`；
2. 用 `ServiceLoader` 读取 `META-INF/services/com.nm.plugin.api.Plugin` 声明的实现；
3. 为每个插件构建**独立的 `PluginContext`**，再调用 `init()` 登记路由、扩展点、守卫；
   `init()` 抛异常时记录日志并跳过该插件（`OutOfMemoryError` 等不可恢复错误除外）；
4. `PluginRouteConfiguration` 把所有路由汇总成单个 `RouterFunction` Bean 挂进 Spring MVC；
5. `plugins/` 目录不存在或为空时，回退扫描 classpath（便于 IDE 内直接运行）。

**边界与限制**

- 插件在**启动期**装载，不支持运行时热插拔；新增/替换插件 jar 需重启进程（保持实现简单的有意选择）。
- 所有插件共用同一个 `URLClassLoader`（仅 `PluginContext` 按插件隔离），因此**插件之间不能出现同名类**，
  也不要在一个插件的 jar 里打入与宿主不同版本的同一依赖。
- 升级插件时先删掉旧的 `nm-plugin-*.jar` 再放入新 jar：新旧同存时 `ServiceLoader` 可能加载到旧版本。
- 能写 `plugins/` 目录即可执行代码 —— 部署时该目录应属主为应用用户、权限 `700`。
- 插件接口发生变更时，需同步重新编译所有插件（本例 `PluginContext` 新增 `getSecretCipher()` 即属此类）。
- 插件仓库已同步升级到 Spring Boot 4 / Jackson 3（`tools.jackson.*`，`captcha` 2.2.0），宿主**不再**
  内置 Jackson 2；仍按 Boot 3 / Jackson 2 编译的旧插件（如 2.1.0 及以前的 `captcha`、旧 `turnstile`）
  请先换成新 jar 再放入 `plugins/`，否则启动时会被隔离为 `failed`。

---

## 快速开始

本仓库只含**宿主与契约**，插件实现（`oauth` / `register` / `captcha` / `pilot`）在
[NanmoWeb/nm-account-plugins](https://github.com/NanmoWeb/nm-account-plugins) 单独构建。
没有任何插件时站点可以启动，但 `/api/register` 返回 `503`，也没有 `/oauth/**` 端点。

### 方式一：Docker Compose（含数据库）

```bash
# 1) 先构建插件（需要 JDK 17 + Maven），把产出的 jar 放进本仓库的 plugins/
git clone https://github.com/NanmoWeb/nm-account-plugins && cd nm-account-plugins
mvn -DskipTests package
# 产物：oauth/target/nm-plugin-oauth-*.jar、register/target/nm-plugin-register-*.jar、
#       captcha/target/nm-plugin-captcha-*.jar、pilot/target/nm-plugin-pilot-*.jar

# 2) 启动宿主 + 数据库（plugins/ 通过卷挂载进容器）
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
# 产物：nm-account-core/target/nm-core-1.0.0-SNAPSHOT.jar（插件 jar 需从插件仓库另行构建）

DB_HOST=localhost DB_PORT=5432 DB_NAME=nm_account \
DB_USER=nm DB_PASSWORD=你的密码 \
INIT_ADMIN_PASSWORD='一个强密码' \
java -jar nm-account-core/target/nm-core-1.0.0-SNAPSHOT.jar
```

启动后 `http://localhost:8080`。`schema.sql` 由 `DatabaseInitializer` 在启动时幂等执行（建表 + 演示 OAuth 客户端），
**不包含任何账号**。

> 插件 jar 放到运行目录的 `plugins/` 下（或用 `PLUGIN_DIR` 指定目录）后重启即可启用对应能力。
> `plugins/` 目录不存在或为空时，`PluginManager` 会回退扫描 classpath（便于 IDE 内直接运行）。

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
| `REGISTER_COHORT` | `2029` | 借书证届数；级数 = 届数 − 3（`plugins.register.cohort`） |
| `REGISTER_STUDENT_PREFIX` | `31010420083` | 学籍号固定前缀（`plugins.register.student-prefix`） |
| `plugins.register.issuer` | 空 | OIDC issuer / discovery 端点前缀；留空则按 `X-Forwarded-Proto` + `X-Forwarded-Host` 推导，反向代理未透传时需固定 |
| `plugins.oauth-server.token-ttl-hours` | `2` | OAuth 访问令牌 / `id_token` 有效期（小时） |
| `plugins.pilot.max-per-minute` | `20` | 邀请码注册：同一 IP 每分钟最多提交次数 |

> 登录限流阈值不在配置文件里，而是在管理后台「安全设置」修改，存于 `nm_setting`：
> `security.login.max-failures`（默认 5）、`security.login.lock-minutes`（默认 15）、`security.login.window-minutes`（默认 15）。

> ⚠️ `data/secret.key` 是 Turnstile secret 等密文的解密密钥，**必须随备份保留**。
> 丢失或更换 `APP_SECRET` 会导致历史密文无法解密，需在管理后台重新保存相关配置。

---

## 数据模型

| 表 | 用途 | 关键约束 |
|---|---|---|
| `nm_user` | 账号 | `username` 唯一；`uq_nm_user_card_number` 保证证件号唯一；`student_no` 唯一（8 位派生学号，业务主键）；`gender` 记录性别；`apply_code` 为注册申请查询码（唯一）；`school_id` / `is_rep` 供外校试点使用 |
| `nm_class_roster` | 班级花名册 | 按 `(级数, 班级)` 记录男/女人数，用于校验学籍号末四位 |
| `access_token` | 账号站会话令牌 | 7 天过期，登出即删 |
| `nm_setting` | 通用键值配置（Turnstile sitekey/secret 等） | `*.secret` 以 AES-GCM 密文存储 |
| `oauth_client` | OAuth 客户端登记 | `client_secret` 存 BCrypt 散列；`redirect_uri` 支持逗号分隔多地址 |
| `oauth_code` | 一次性授权码 | 10 分钟有效；同时保存 PKCE challenge、scope、nonce |
| `oauth_access_token` | OAuth 访问令牌 | 有效期由 `plugins.oauth-server.token-ttl-hours` 决定（默认 2 小时）；记录授予的 scope |
| `oauth_signing_key` | OIDC 签名密钥 | RSA 2048，私钥 AES-GCM 加密入库，`kid` 用于 JWKS |
| `nm_school` | 外校试点学校 | `quota` 名额上限（也是邀请码总池上限）；`prefix` 邀请码前缀（两位大写字母，缺省按学校代码推断）；`rep_username` 登记后，该用户名注册即置 `is_rep` |
| `nm_invite_code` | 外校试点邀请码 | 全局唯一、一次性；核销写 `used_by / used_at`；格式 `[A-Z]{2}-[A-Z2-9]{8}` |

> 所有表（含 `nm_school`、`nm_invite_code`）都由宿主的 `schema.sql` 建立，业务读写则分属不同模块：
> `oauth_*` 由 `oauth` 插件使用，`nm_school` / `nm_invite_code` 由 `pilot` 插件使用。

---

## 前端实现

- 页面为静态 HTML + **Vue 3**（`register.html` / `admin.html` / `status.html`，脚本在 `static/js/*-app.js`），无打包步骤；
- Vue 使用**自托管运行时构建** `vendor/vue.runtime.global.prod.js`，页面用渲染函数（`h()`）
  而非模板字符串 —— 这样不需要 CSP 的 `unsafe-eval`；
- 管理后台的「显示列」偏好保存在 `localStorage`（键 `nm.admin.userColumns`），
  至少保留一列，避免出现空表；
- 视觉保持 Material 简约风格：默认主题的 token 值与改版前一致（主色 `#1a73e8`、卡片圆角 10px、
  按钮/输入框 6px、Roboto / PingFang 字体栈），品牌素材位于 `static/img/`。

### 主题系统（`window.NMTheme`）

主题由 `static/theme.js` 统一定义、获取与切换，样式通过 CSS 变量 `--nm-*` 消费：

- **内置主题**：`default`（简约蓝，默认）、`brand`（南模绛红）、`dark`（深色）；
  token 分 `colors` / `fonts` / `radii` / `spacing` / `shadows` / `motion` / `layout` 七组，
  如 `colors.primary` → `--nm-color-primary`、`radii.lg` → `--nm-radius-lg`、`spacing.4` → `--nm-spacing-4`；
- **接口**：
  - `NMTheme.list()`：列出已注册主题摘要；
  - `NMTheme.get(id)` / `NMTheme.tokens(id)`：获取完整主题配置 / token 树（未覆盖项继承 default）；
  - `NMTheme.value(path, id?)` / `NMTheme.varName(path)`：读取当前主题某个 token / 对应 CSS 变量名；
  - `NMTheme.current()`：当前主题 id；
  - `NMTheme.set(id)`（别名 `apply`）：切换主题并持久化到 `localStorage['nm.theme']`，写入内联 CSS 变量；
  - `NMTheme.register(def)`：注册或覆盖主题，返回解析后的配置；
  - `NMTheme.onChange(fn)`：订阅切换事件；`NMTheme.mount(el)`：手动挂载切换控件；
- **接入方式**：页面 `<head>` 同步引入 `/theme.js`，CSS 全部使用 `--nm-*`（旧变量 `--primary` 等保留为别名）；
  任意 `[data-theme-switcher]` 容器会自动挂载主题切换控件；URL 加 `?theme=brand` 可临时预览指定主题（不落盘）；
- **扩展示例**：

  ```js
  NMTheme.register({
    id: 'high-contrast', name: '高对比度', mode: 'light',
    tokens: {
      colors: { primary: '#0b57d0', border: '#5f6368' },
      radii: { lg: '8px' },
      spacing: { 4: '14px' }
    }
  });
  ```

- **已接入范围**：登录 / 注册 / 状态查询（左品牌区 + 右表单分栏，移动端折叠）、首页、个人中心、
  管理后台、错误页、OAuth 授权确认页（oauth 插件 1.3.0+，右上角同步切换控件）。

## HTTP 接口

### 核心

| 方法 | 路径 | 鉴权 | 说明 |
|---|---|---|---|
| `POST` | `/api/login` | 公开 | 登录；写 `nm_token` Cookie 并返回 Bearer token；失败 5 次后 `429` |
| `POST` | `/api/logout` | 会话 | 退出并清除 Cookie |
| `GET` | `/api/me` | 会话 | 当前用户资料 |
| `POST` | `/api/me/password` | 会话 | 自助改密（校验旧密码，新密码 6–64 位） |
| `POST` | `/api/register` | 公开 | 委托注册插件；依次执行守卫链；未装插件返回 `503`；成功时返回 `applyCode`（申请查询码） |
| `GET` | `/api/registration/status?code=NM-XXXXXXXX` | 公开 | 凭查询码查询注册申请状态（提交后 5 分钟内为 `pending` 审核中，之后为 `approved` 已通过）；同 IP 每分钟 30 次 |
| `GET` | `/api/plugins` | 公开 | 插件清单，`status` 为 `running` 或 `failed` |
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
| `GET` | `/api/admin/oauth-clients` | admin：应用列表 |
| `POST` | `/api/admin/oauth-clients` | admin：新建应用（表单参数；密钥留空自动生成，明文仅返回一次） |
| `POST` | `/api/admin/oauth-clients/{clientId}/secret` | admin：重置密钥（返回新明文） |
| `DELETE` | `/api/admin/oauth-clients/{clientId}` | admin：删除应用（同时吊销其令牌与授权码） |
| `GET` | `/.well-known/openid-configuration` | OIDC 发现文档（端点、算法、scope） |
| `GET` | `/.well-known/jwks.json` | RS256 公钥集，供客户端验签 `id_token` |

### 外校试点（pilot 插件）

| 方法 | 路径 | 鉴权 | 说明 |
|---|---|---|---|
| `GET` | `/api/pilot/info` | 公开 | 试点学校、名额与剩余数（不披露邀请码） |
| `POST` | `/api/pilot/register` | 公开 | 凭一次性邀请码注册（核销 + 建号 + 发放查询码，事务；单 IP 限流） |
| `GET` | `/api/pilot/rep` | 本校负责人 | 本校名额、邀请码列表与成员名单 |
| `POST` | `/api/pilot/rep/codes` | 本校负责人 | 批量生成本校邀请码（`{count}`，受名额与已发放数约束） |
| `DELETE` | `/api/pilot/rep/codes/{code}` | 本校负责人 | 作废本校未使用邀请码 |
| `GET` | `/api/admin/pilot` | admin | 学校名额（含已发放/已用/未用/剩余）与邀请码明细 |
| `POST` | `/api/admin/pilot/rep` | admin | 登记学校负责人（`{schoolCode, username}`，可提前登记未注册用户名） |
| `POST` | `/api/admin/pilot/schools` | admin | 新增学校（`{code, name, prefix?, quota, repUsername?}`），并生成对应数量的邀请码 |
| `PATCH` | `/api/admin/pilot/schools/{code}` | admin | 修改校名 / 名额 / 负责人（名额不得低于已发放邀请码数或已用数） |
| `POST` | `/api/admin/pilot/codes` | admin | 批量生成邀请码（`{schoolCode, count}`，已发放总数不超过名额） |
| `DELETE` | `/api/admin/pilot/codes/{code}` | admin | 作废未使用邀请码 |

### 其他

| 方法 | 路径 | 说明 |
|---|---|---|
| `GET` | `/api/captcha/config` | 返回 `{enabled, provider, sitekey?, capEndpoint?}`，供注册页渲染组件；secret 永不下发 |
| `GET` | `/api/turnstile/sitekey` | 1.x 兼容接口（仅 Turnstile 提供商有效；新页面已改用上面这个） |

### 页面

| 干净地址（旧地址） | 说明 |
|---|---|
| `/` | 首页 |
| `/login`（`/login.html`） | 登录（支持 `?redirect=` 回跳） |
| `/register`（`/register.html`） | 注册 |
| `/status`（`/status.html`） | 注册申请状态查询 |
| `/profile`（`/profile.html`） | 个人中心（外校账号显示学校名 / 试点负责人，并给出试点管理入口） |
| `/pilot`（`/pilot.html`） | 试点负责人自助面板（需本校负责人） |
| `/admin`（`/admin.html`） | 管理后台（需 admin；用户表列可勾选显示，偏好存 localStorage） |
| `/oauth/callback.html` | OAuth 演示客户端回调页（由 `oauth` 插件提供） |

---

## 注册流程

`POST /api/register` 的执行顺序：

1. **守卫链**（`RegistrationGuard`，按插件注册顺序）：`captcha` 校验人机验证 token
   （提供商可配为 Turnstile 或 Cap）；未配置密钥时自动放行。
2. **注册实现**（`RegistrationHandler`，`register` 插件 v1.8.0）：
   - 用户名 3–32 位 `[A-Za-z0-9_]`，真实姓名 1–32 字符；
   - 证件二选一：**学籍号** 或 **借书证号**（见下）；
   - 证件号与用户名均做查重，命中即拒绝（并发下由唯一索引兜底，捕获 `DuplicateKeyException`）。
3. 通过后写入 `nm_user`（BCrypt），返回成功；默认角色 `user`。

### 学籍号（页面只采集后六位）

完整学籍号 19 位，但**注册页只让用户填后六位**，其余部分由服务端按配置补全：

```
完整：31010420083 | 2026 | 0001
      └─ 固定前缀(11)┘ └级数(4)┘ └全班顺次序号(4)┘
采集：             26 | 0001      ← 级数后两位 + 顺次序号，共 6 位
```

| 段 | 规则 |
|---|---|
| 前缀 | 固定 `31010420083`（配置项 `plugins.register.student-prefix`） |
| 级数 | 4 位入学年份，**级数 + 3 = 借书证届数**（当前仅 `2026` → 2029 届） |
| 末四位 | **全班顺次序号**：学号 `0101` 的同学对应 `0001`，按学号升序连续编号 |

> 服务端同时兼容完整 19 位输入（便于批量导入），页面只暴露后六位。

**末四位怎么算**：把全级学生按「班号升序 → 班内女生 01–50 → 班内男生 51–99」排成一列，
从 `0001` 开始数。因此末四位与学号（班级+班内序号）是一一对应的，可由班级花名册反查。

> 号段划分固定不变：每班 **01–50 为女生**、**51–99 为男生**。由于 51–99 段人数更多，
> 全级男生（296）显著多于女生（191），男生学号主要落在 51–80（个别班延伸到 86）。

| 学籍号末四位 | 学号 | 班级 / 序号 | 性别 |
|---|---|---|---|
| `0001` | `0101` | 1 班 01 号 | 女 |
| `0023` | `0123` | 1 班 23 号（1 班女生最后一人） | 女 |
| `0024` | `0151` | 1 班 51 号（1 班男生第一人） | 男 |
| `0059` | `0186` | 1 班 86 号（1 班男生最后一人） | 男 |
| `0060` | `0201` | 2 班 01 号 | 女 |
| `0487` | `1082` | 10 班 82 号（全级最后一人） | 男 |

- 注册时必须选择**性别**，服务端按末四位反查出性别并比对，不一致直接拒绝；
- **所有证件号相关的校验失败统一返回「卡号错误」**，不区分具体原因（避免被用来枚举有效卡号）；
- 末四位超出 `0001–本届总人数` 会被拒绝；花名册未登记的级数暂不支持学籍号注册（可改用借书证号）。

**2026 级各班人数与对应区间（`nm_class_roster`）**

| 班级 | 女生 | 男生 | 学号（女） | 学号（男） | 末四位（女） | 末四位（男） |
|---|---|---|---|---|---|---|
| 1 | 23 | 36 | 0101–0123 | 0151–0186 | 0001–0023 | 0024–0059 |
| 2 | 20 | 29 | 0201–0220 | 0251–0279 | 0060–0079 | 0080–0108 |
| 3 | 22 | 21 | 0301–0322 | 0351–0371 | 0109–0130 | 0131–0151 |
| 4 | 22 | 26 | 0401–0422 | 0451–0476 | 0152–0173 | 0174–0199 |
| 5 | 21 | 27 | 0501–0521 | 0551–0577 | 0200–0220 | 0221–0247 |
| 6 | 22 | 26 | 0601–0622 | 0651–0676 | 0248–0269 | 0270–0295 |
| 7 | 16 | 32 | 0701–0716 | 0751–0782 | 0296–0311 | 0312–0343 |
| 8 | 14 | 34 | 0801–0814 | 0851–0884 | 0344–0357 | 0358–0391 |
| 9 | 15 | 33 | 0901–0915 | 0951–0983 | 0392–0406 | 0407–0439 |
| 10 | 16 | 32 | 1001–1016 | 1051–1082 | 0440–0455 | 0456–0487 |

> 全级共 487 人（**女 191 / 男 296**）。号段划分不变，仅性别归属不同；人数调整后更新
> `nm_class_roster`，区间自动重算。
> 约束：每班女生人数 ≤ 50、男生人数 ≤ 49（否则两段序号会重叠）。

### 借书证号（9 位）

```
2029 | 01 | 23 | 5
└届数┘ └班┘ └序号┘ └校验位┘
```

- 前 4 位届数（当前仅 `2029`），第 9 位为加权校验位
  `(2 + 8·d5 + 9·d6 + 8·d7 + 9·d8 + gd) % 10`，`gd = 序号首位 ≥ 5 ? 0 : 1`；
- 性别由序号自动推断（01–50 为女生、51–99 为男生）；若显式传了性别且与序号矛盾，则拒绝。

### 派生学号（业务主键）

两种证件都会派生出 **8 位学号** = 届数(4) + 班级(2) + 序号(2)，即借书证号去掉校验位，
写入 `nm_user.student_no` 并建唯一索引。因此同一名学生无论用学籍号还是借书证号，
**都只会注册成功一次**；数据库仍以自增 `id` 作代理主键（JWT `sub` 等场景使用）。

**唯一性口径（自助注册与后台建号一致）**

| 维度 | 规则 |
|---|---|
| 用户名 | 全局唯一（不区分大小写） |
| 学号 `student_no` | 全局唯一（由证件号派生，或后台手工填写） |
| **姓名 + 学号** | 组合唯一：同名且同学号视为同一名学生，**后台已建的账号会挡住自助注册**，反之亦然 |
| 姓名 | **不单独唯一**（存在同名同学，如两名「王俊琦」） |

> 后台「创建账号」可选填 8 位学号；一旦填写即参与上述校验，提示分别为
> 「该姓名与学号已存在」与「该学号已被其他姓名的账号占用」。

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
- 客户端可在**管理后台 → OAuth 应用**登记（也支持直接写 `oauth_client` 表），
  `client_secret` 以 BCrypt 存储 —— 明文只在创建/重置时展示一次，务必当场保存。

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
| `依赖漏洞扫描 · OSV` | 下载上一步的 core jar，解析其依赖并比对 OSV 数据库，`HIGH` 及以上阻断 |

插件实现（`nm-account-plugins`）与 Halo 插件（Gradle）的 CI 分别位于各自仓库。
依赖升级后若新扫出无法立即修复的漏洞，需在 `.osv-allowlist.json` 登记豁免并写明依据，
复扫结论同步到 [SECURITY-AUDIT.md](SECURITY-AUDIT.md)。

本地手工跑漏洞扫描：

```bash
python3 scripts/osv_scan.py --jar nm-account-core/target/nm-core-1.0.0-SNAPSHOT.jar --fail-on HIGH
```

豁免必须登记在 `.osv-allowlist.json`，并写明「为何不可达 + 何时失效」。

---

## 目录结构

```
nm-account/                      # 宿主仓库（账户站）
├── pom.xml                      # 父 POM：Spring Boot 4 BOM（+ 按需版本覆盖位）
├── nm-account-plugin-api/       # 契约层（Plugin / PluginContext / 扩展点 / SecretCipher）
├── nm-account-core/             # 宿主：账户、会话、管理后台、插件装载、静态页面
│   └── src/main/resources/static/   # 前端页面（Vue 3 运行时构建，无需打包）
│       ├── style.css            # 设计系统与默认主题 token（--nm-*）
│       ├── theme.js             # 主题接口 NMTheme（定义 / 获取 / 切换 / 注册主题）
│       └── img/                 # 品牌 mark 与 favicon
├── docs/SSO.md                  # SSO 接入配置说明（含 PKCE / OIDC）
├── scripts/osv_scan.py          # 依赖漏洞扫描
├── .github/workflows/ci.yml     # CI
├── LICENSE                      # MIT Non-Commercial（MIT-NC）
├── .osv-allowlist.json          # OSV 豁免清单（须写明原因与失效条件）
├── SECURITY-AUDIT.md            # 安全审计报告
├── DEPLOY.md                    # 部署与排错手册（二十余章，按踩坑顺序追加）
├── TODO.md                      # 已完成事项与后续计划
├── Dockerfile / docker-compose.yml / .dockerignore
├── plugins/                     # 运行期放置插件 jar（*.jar 已 gitignore）
├── assets/branding/             # 品牌素材：logo 抠图与各尺寸 favicon 源文件
└── data/                        # 运行时生成：配置加密密钥（不入库）
```

**相关仓库**

- 插件集合（OAuth / 注册 / 人机验证 / 外校试点 + SDK）：<https://github.com/NanmoWeb/nm-account-plugins>
- Halo 插件（注册门禁 + 账号站登录）：<https://github.com/NanmoWeb/halo-plugin-oauth-register>
  （注册前强制 OAuth 验证、用户中心「账号站绑定」页签、已绑定账号一键登录、控制台对照表管理页；
  支持任意标准 OAuth 2.0 / OIDC 服务端；Gradle 独立构建、独立发版）

---

## 接手指南

**先读什么**

1. 本文「架构」「插件机制」两节，弄清「宿主 / 契约 / 插件」三层及其依赖方向；
2. [DEPLOY.md](DEPLOY.md) 第二十章以后：插件拆分、学籍号规则、前端结构、人机验证等踩坑记录；
3. [docs/SSO.md](docs/SSO.md)：第三方系统（含 Halo 插件）如何接入登录；
4. [TODO.md](TODO.md)：已做的事与尚未做的事。

**三个仓库的关系**

```
nm-account（宿主 + plugin-api 契约）  ←── 同源副本 ──  nm-account-plugins/sdk
        │                                              │
        │ 运行期从 plugins/ 装载                        ├─ oauth / register / captcha / pilot
        ▼                                              └─ 各自产出 nm-plugin-*.jar
nm-core.jar
        ▲
        │ OAuth 2.0 授权码流程
halo-plugin-oauth-register（博客侧：注册门禁、账号绑定、一键登录）
```

- 改了 `nm-account-plugin-api` 的接口 → 在 `nm-account-plugins` 仓库执行
  `./scripts/sync-sdk.sh ../nm-account` 同步 sdk，并**重新编译所有插件**；两边签名不一致会在运行时报
  `AbstractMethodError`。

**常用操作**

| 想做什么 | 怎么做 |
|---|---|
| 本地跑起来 | `mvn -DskipTests package` → 启动 core jar；插件 jar 放 `plugins/` |
| 加一个插件 | 在 `nm-account-plugins` 新建模块，实现 `Plugin` 并登记 `META-INF/services`；参考 `pilot` |
| 改前端 | 直接改 `nm-account-core/src/main/resources/static/`，用渲染函数 `h()`，不要引入需要 `unsafe-eval` 的模板；样式走 `--nm-*` token，主题通过 `NMTheme` 扩展 |
| 发版到线上 | 线上为 1Panel「Java 运行环境」，直接挂载宿主目录运行：替换 jar（及 `plugins/*.jar`）后重启容器 `NMAccount` |
| 排查插件问题 | `GET /api/plugins` 看 `failed`，再到启动日志里搜 `插件 .* 初始化失败` |

**容易踩的坑**

- `data/secret.key`（或 `APP_SECRET`）丢失后，`*.secret` 配置将无法解密，**部署时不要删 `data/`**。
- 升级插件时旧 jar 必须先删，否则 `ServiceLoader` 可能加载到旧版本。
- Halo 侧手动替换插件 jar 时要保持原文件名（Halo 按文件名记录插件位置），改名会导致插件不被加载。
- 容器内 DNS 异常（Halo 容器解析不了本站域名）时，重建容器即可刷新 Docker 的上游 DNS 配置。

---

## 开源协议

本项目采用 **MIT Non-Commercial License（MIT-NC，MIT 非商业许可）**，见 [LICENSE](LICENSE)。

- ✅ 允许：个人、教育、研究等**非商业**用途下的使用、复制、修改、合并、发布与再分发（须保留版权声明与许可声明）。
- ❌ 禁止：未经版权人书面许可的**任何商业用途**（含将本软件或其衍生作品作为付费 / 带广告的服务对外提供）。
- 商业授权请联系版权人 **NanmoWeb**。
