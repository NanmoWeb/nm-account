# NM Account · 模块化账户管理系统

基于 **Java 17 + Spring Boot 3** 的账户管理网页系统，核心特点是**可模块化扩展的插件机制**，数据层使用 **PostgreSQL**。

## 架构总览

```
┌─────────────────────────────────────────────────────┐
│                   前端 (静态页面)                     │
│   index.html / oauth/callback.html                  │
└──────────────────────┬──────────────────────────────┘
                       │ HTTP / REST
┌──────────────────────▼──────────────────────────────┐
│              nm-core（宿主 / 核心模块）               │
│  ┌────────────┐ ┌──────────────┐ ┌───────────────┐  │
│  │ 账户业务    │ │ 插件加载器     │ │ 注册端点"插座" │  │
│  │ /api/login │ │ PluginManager │ │ /api/register │  │
│  │ /api/me    │ │ ServiceLoader │ │ (委托扩展点)   │  │
│  │ /api/...   │ │ RouterFunction│ └───────┬───────┘  │
│  └────────────┘ └──────┬───────┘         │          │
└─────────────┬──────────┼─────────────────┼──────────┘
              │          │ 统一契约 (nm-plugin-api)
              │  ┌───────▼───────────┐ ┌───▼────────────┐
              │  │ nm-plugin-oauth   │ │ nm-plugin-register│
              │  │ OAuth2 验证服务器  │ │ 注册模块(逻辑留空) │
              │  │ /oauth/**         │ │ RegistrationHandler│
              │  └───────────────────┘ └────────────────┘
┌─────────────▼──────────────────────────────────────┐
│                  PostgreSQL                          │
│  nm_user / access_token / oauth_client / oauth_code │
└─────────────────────────────────────────────────────┘
```

## 模块职责边界

| 模块 | 职责 | 不负责 |
|------|------|--------|
| **nm-plugin-api** | 纯契约层：`Plugin` 生命周期、`PluginContext` 门面、`RegistrationHandler` 扩展点 | 任何业务实现 |
| **nm-core（宿主）** | 账户业务（登录/令牌/账户列表）、插件发现与路由挂载、前端托管、数据库建表 | OAuth 协议细节、注册业务逻辑 |
| **nm-plugin-oauth** | OAuth2 授权码全流程（authorize / token / userinfo），自持 `oauth_*` 表 | 用户凭据存储（复用核心 `nm_user` 与会话） |
| **nm-plugin-register** | 挂载 `RegistrationHandler` 占位实现（**业务逻辑留空，仅预留接口**） | — |

依赖方向：`core → plugin-api ← 各插件`。插件之间零依赖，插件不依赖核心实现，只依赖契约。

## 插件接口设计（三要素）

1. **`Plugin`（生命周期）**：`id() / name() / version() / init(ctx) / destroy()`。所有插件的统一入口。
2. **`PluginContext`（能力门面）**：插件与宿主交互的唯一通道——
   - `getDataSource()`：共享 PostgreSQL 数据源
   - `registerRoute(pattern, method, handler)`：注册 HTTP 路由（函数式端点，无需触碰 Spring 容器）
   - `registerExtension(type, impl)` / `getExtension(type)`：扩展点登记与查询
   - `getConfig()`：读取 `application.yml` 中 `plugins.<id>.*` 配置
3. **扩展点接口**（如 `RegistrationHandler`）：核心定义"插座"，插件提供"插头"。核心端点 `/api/register` 每次请求时向 `PluginManager` 查询扩展实现并委托，未加载时返回 503。

## 统一注册与加载机制

- **发现**：Java SPI——插件 jar 内声明 `META-INF/services/com.nm.plugin.api.Plugin`。
- **加载**：宿主启动时 `PluginManager.loadAll()` 通过 `ServiceLoader` 逐一实例化并 `init()`。
- **路由挂载**：各插件 `init` 中注册的路由由 `PluginRouteConfiguration` 汇总为一个 `RouterFunction` Bean 挂进 Spring MVC。
- **扩展点挂载**：`registerExtension` 写入宿主级注册表，任何一方（含其他插件）可通过 `getExtension` 消费。
- **增删插件** = 增删 classpath 上的 jar（当前为 Maven 依赖装配；将来可替换为独立 ClassLoader 热插拔，`PluginContext` 门面已为此留出隔离层）。

## 快速开始

```bash
# 1. 准备 PostgreSQL 并创建库
createdb nm_account

# 2. 打包（内含建表 schema.sql 与演示数据 data.sql，幂等）
mvn package -DskipTests

# 3. 启动（可用环境变量覆盖 DB_HOST/DB_USER/DB_PASSWORD 等）
DB_PASSWORD=你的密码 java -jar nm-core/target/nm-core-1.0.0-SNAPSHOT.jar

# 4. 访问 http://localhost:8080  （演示账号 admin / admin123）
```

## 前端页面

| 页面 | 说明 |
|------|------|
| `/`（index.html） | 首页（用户端入口） |
| `/login.html` | 登录（支持 `?redirect=` 回跳） |
| `/register.html` | 注册 |
| `/profile.html` | 个人中心 |
| `/admin.html` | 管理后台（用户管理 + 插件管理，需 admin 角色） |
| `/oauth/authorize`（GET） | Google 风格授权确认页（consent） |

会话机制：登录后写入 HttpOnly Cookie `nm_token`（也返回 Bearer token），
浏览器页面走 Cookie，API/插件走 `Authorization: Bearer`，二者等价。

## API 一览

| 端点 | 来源 | 说明 |
|------|------|------|
| `POST /api/login` | 核心 | 登录，写 Cookie + 返回 Bearer token |
| `POST /api/logout` | 核心 | 退出登录，清除 Cookie |
| `GET /api/me` | 核心 | 当前用户信息（Cookie/Bearer） |
| `GET /api/admin/users` | 核心 | 用户列表（需 admin） |
| `DELETE /api/admin/users/{id}` | 核心 | 删除用户（需 admin，保护初始管理员） |
| `GET /api/plugins` | 核心 | 已加载插件清单 |
| `POST /api/register` | 核心→注册插件 | 委托 `RegistrationHandler`（当前返回"逻辑留空"提示） |
| `GET /oauth/authorize` | OAuth 插件 | 授权端点（未登录跳登录页，已登录渲染确认页） |
| `POST /oauth/authorize` | OAuth 插件 | 确认页提交"继续/取消" |
| `POST /oauth/token` | OAuth 插件 | 授权码换 access_token |
| `GET /oauth/userinfo` | OAuth 插件 | OAuth 令牌换用户信息 |

## 环境说明（本机编译）

```bash
# 本机无系统 Maven，已安装到项目 .maven/ 目录；根分区紧张、JVM 需调小
cd /home/jack/Code/nm-account
MAVEN_OPTS="-Xmx512m -Xss512k" .maven/bin/mvn -q \
  -Dmaven.repo.local=/home/jack/.m2/repository package -DskipTests
```
