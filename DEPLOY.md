# NM Account 部署注意事项

> 编译产物：核心 `nm-account-core/target/nm-core-1.0.0-SNAPSHOT.jar`（Spring Boot 可执行 fat jar，约 25MB）  
> 与插件 `plugins/` 目录下的独立插件 jar（oauth / register / captcha / pilot）。

## 一、前置依赖

| 依赖         | 版本要求         | 说明                                              |
| ---------- | ------------ | ----------------------------------------------- |
| JRE        | **17+**      | 项目以 Java 17 编译；本机编译用的是 JDK 25，运行可用 JRE 17/21/25 |
| PostgreSQL | 12+          | 需提前创建数据库，建议独立账号                                 |
| Maven      | 3.9+（仅编译时需要） | 本机已内置于 `.maven/`，无需系统安装                         |

## 二、编译

```bash
cd /home/jack/Code/nm-account
MAVEN_OPTS="-Xmx512m -Xss512k" .maven/bin/mvn -q \
  -Dmaven.repo.local=/home/jack/.m2/repository clean package -DskipTests
```



> ⚠️ 本机环境特殊注意：根分区空间紧张、JVM 需调小 `-Xmx512m -Xss512k`；  
> 当前 root 用户 `HOME=/home/jack`，Maven 默认找 `/root/.m2`，故显式指定  
> `-Dmaven.repo.local=/home/jack/.m2/repository`。换到正常 CI/服务器环境可去掉这些参数。

## 三、数据库准备

1. 创建数据库与账号：

```sql
CREATE DATABASE nm_account;
CREATE USER nm WITH PASSWORD '你的密码';
GRANT ALL PRIVILEGES ON DATABASE nm_account TO nm;
```

1. 建表与种子数据**自动完成**：应用启动时由 `DatabaseInitializer` 执行 `schema.sql`  
   （`CREATE TABLE IF NOT EXISTS`，幂等）与 `data.sql`（`ON CONFLICT DO NOTHING`，幂等），无需手动导入。  
   连接失败时会在日志中输出**带排查指引的友好错误信息**（见下方"连接失败日志示例"）。
2. 涉及的表：`nm_user`（用户+角色）、`access_token`（核心会话）、  
   `oauth_client` / `oauth_code` / `oauth_access_token`（OAuth 插件）。

## 四、启动

```bash
DB_HOST=localhost DB_PORT=5432 DB_NAME=nm_account \
DB_USER=nm DB_PASSWORD='你的密码' \
java -jar nm-account-core/target/nm-core-1.0.0-SNAPSHOT.jar
# 注意：插件不再打进 fat jar，需保证工作目录下 plugins/ 内有各插件 jar
# （构建后执行：mkdir -p plugins && cp nm-account-plugin-*/target/nm-plugin-*.jar plugins/）
# 可用环境变量 PLUGIN_DIR 或 -Dplugin.dir 自定义插件目录
```

全部配置项（均可用环境变量覆盖）：

| 配置            | 默认值        | 说明                           |
| ------------- | ---------- | ---------------------------- |
| `DB_HOST`     | localhost  | 数据库主机                        |
| `DB_PORT`     | 5432       | 数据库端口                        |
| `DB_NAME`     | nm_account | 数据库名                         |
| `DB_USER`     | postgres   | 数据库账号                        |
| `DB_PASSWORD` | postgres   | 数据库密码                        |
| `server.port` | 8080       | 应用端口（可用 `--server.port=` 覆盖） |

## 五、访问与验证

- 首页：`http://<host>:8080/`
- 演示账号：**admin / admin123**（管理员角色）
- 建议验证路径：
  1. 登录 `/login.html` → 首页变为「进入个人中心」
  2. 个人中心 `/profile.html` 显示账号信息
  3. 管理后台 `/admin.html` 能看用户列表、删除用户（admin 账号受保护）
  4. 注册 `/register.html` → 返回"注册逻辑留空"提示（预期行为）

## 六、安全与运维注意事项

1. **修改默认密码**：`data.sql` 中 admin 密码为 BCrypt 哈希（明文 admin123），上线前务必改掉。  
   可用 `AdminController` 之外的方式或后续插件功能重置；演示种子数据 `ON CONFLICT DO NOTHING`  
   只在首次启动插入，改密码后不会覆盖。
2. **数据库初始化**：`spring.sql.init.mode=never`（关闭自动执行），改由 `DatabaseInitializer`  
   组件手动执行 `schema.sql` + `data.sql`（幂等脚本，每次启动重跑安全），并在连接失败时输出友好日志。  
   若未来脚本包含非幂等 DDL，请迁移到 Flyway/Liquibase。
3. **会话令牌**：`access_token` 有效期 7 天，存在库中；HttpOnly Cookie（`nm_token`）  
   默认 `SameSite=Lax`。生产建议加 HTTPS、缩短有效期、考虑撤销列表。
4. **OAuth 客户端密钥**：`data.sql` 中 `demo-app` 的 `client_secret` 为 BCrypt 哈希，  
   明文是 `demo-secret`（仅演示用），生产务必替换并配置真实 `redirect_uri`。
5. **无独立用户注册**：注册模块业务逻辑留空（占位 `RegistrationHandler`），  
   目前只能靠种子数据/管理端管理用户；实现注册逻辑时替换该扩展点即可，核心零改动。
6. **数据库连接**：驱动为 `org.postgresql:postgresql`（runtime），fat jar 已内置。
7. **反向代理**：如需域名/HTTPS，在 Nginx/Caddy 后加 `X-Forwarded-*` 头，  
   Spring Boot 需按需配置 `server.forward-headers-strategy`。

## 七、插件装卸

- **核心与插件分开打包**：fat jar 只含宿主与插件 API；插件（oauth / register / turnstile）  
  编译为独立 jar，放在 `plugins/` 目录（默认，可用 `PLUGIN_DIR` 环境变量或  
  `-Dplugin.dir` 覆盖），启动时经 URLClassLoader + SPI 装载。
- 部署/升级插件：替换 `plugins/` 中对应 jar 后重启应用即可，核心无需重新打包。
- 新增插件：实现 `com.nm.plugin.api.Plugin`，在 jar 内声明  
  `META-INF/services/com.nm.plugin.api.Plugin`，把 jar 放入 `plugins/` 即可。
- 移除插件：从 `plugins/` 目录删掉对应 jar 重启即可，宿主零改动。
- 插件目录为空时回退扫描 classpath（开发模式）；启动日志打印  
  `[plugin] 加载插件: <id> v<版本> (<名称>) [dir:plugins|classpath]`。

## 八、数据库连接失败日志示例

当 PostgreSQL 不可达时，启动日志会输出如下结构清晰的错误（替代原本十几层嵌套的异常堆栈）：

```
[db] 数据库连接失败 (Database connection failed)
--------------------------------------------------------------
  连接目标 : jdbc:postgresql://localhost:5432/nm_account
  主机     : localhost
  端口     : 5432
  数据库   : nm_account
  用户名   : postgres
  异常信息 : Connection to localhost:5432 refused. ...
  根因     : 连接被拒绝 (connect failed)
--------------------------------------------------------------
  请按以下顺序排查：
   1. PostgreSQL 服务是否已启动？（是否监听 localhost:5432）
   2. DB_HOST 是否正确？容器内请勿用 127.0.0.1 / localhost，应填数据库服务名或宿主机 IP
   3. DB_PORT / DB_NAME / DB_USER / DB_PASSWORD 是否与实际配置一致？
   4. 数据库是否允许该来源的 TCP 连接（listen_addresses / pg_hba.conf）？
==============================================================
```

连接成功时则输出：`[db] 数据库连接成功: PostgreSQL 16.x (host=..., port=..., db=..., user=...)`

## 九、Halo 博客 OAuth 注册门禁插件

> 该插件已拆分到独立仓库：<https://github.com/NanmoWeb/halo-plugin-oauth-register>  
> 本地路径：`/home/jack/Code/halo-plugin-oauth-register`。以下远程构建步骤仍适用，  
> 只是源码目录换成了该独立仓库。

### 9.1 组件关系

| 角色       | 地址                                                                          | 说明                                                                           |
| -------- | --------------------------------------------------------------------------- | ---------------------------------------------------------------------------- |
| 账号站（本工程） | `https://user.nmkangaroo.top`                                               | OAuth2 授权服务器（oauth 插件提供 `/oauth/authorize`、`/oauth/token`、`/oauth/userinfo`） |
| Halo 博客  | `https://nmkangaroo.top`（经 CF）或 `https://c7.nmkangaroo.top:2907`            | 注册页门禁 + 回调接收方                                                                |
| 回调地址     | `https://nmkangaroo.top/apis/oauth-register.api.halo.run/v1alpha1/callback` | 两端必须完全一致                                                                     |

### 9.2 客户端注册（重要）

账号站 `oauth_client.client_secret` 存的是 **BCrypt 哈希**（校验用 `encoder.matches`），  
而 Halo 插件设置里填的是**明文**。因此：

```sql
-- 生成哈希（明文 secret 记为 S）
-- 用 spring-security-crypto: new BCryptPasswordEncoder().encode(S)
INSERT INTO oauth_client(client_id, client_secret, redirect_uri, client_name)
VALUES ('halo', '<BCrypt 哈希>',
        'https://nmkangaroo.top/apis/oauth-register.api.halo.run/v1alpha1/callback',
        'Halo 博客')
ON CONFLICT (client_id) DO UPDATE
  SET client_secret = EXCLUDED.client_secret, redirect_uri = EXCLUDED.redirect_uri;
```

> 曾踩坑：直接把明文写进 `client_secret` 会导致 `/oauth/token` 返回 `401 invalid_client`。

### 9.3 Halo 侧安装

1. 把 `build/libs/halo-plugin-oauth-register-1.0.0.jar`（在独立仓库根目录构建）  
   复制为 `<halo-data>/plugins/oauth-register-1.0.0.jar`（**文件名必须是 `插件名-版本.jar`**，否则 Halo 找不到）。
2. Halo 插件记录不在库里时不会自动注册，需在 `extensions` 表补三条：  
   `Plugin`、`Setting`、`ConfigMap`（`/registry/plugins/...`、`/registry/settings/...`、`/registry/configmaps/oauth-register-config`），  
   或在 Halo 后台用「上传插件」安装（推荐）。
3. 设置值存放在 ConfigMap `oauth-register-config` 的 `general` 键（JSON 字符串）：  
   `enabled` / `authServerUrl` / `clientId` / `clientSecret` / `redirectUri` /  
   `registrationPagePatterns` / `registrationApiPatterns` / `gateMessage`。

### 9.4 两个实现要点（踩坑记录）

- **设置读取**：插件内不用 `ReactiveSettingFetcher`，改为 `ReactiveExtensionClient.fetch(ConfigMap.class, "oauth-register-config")`  
  再手工 JSON 反序列化。前者在手工导入插件记录的场景下会抛  
  `cacheInvalidateWhen expects a value, source completed empty`，导致门禁静默失效。
- **写入数据库的 JSON 转义**：直接 `INSERT ... 'JSON'` 容易多重转义损坏，  
  推荐 `FROM_BASE64('...')` 写入，避免引号/反斜杠被 SQL 层吞掉；  
  校验时用 `mariadb -N --raw --binary-mode` 读取，否则客户端展示会再度转义误导排查。

## 十、远程编译（Azul Zulu 25 + Maven）

服务器现成工具链（一次性安装，已就绪）：

| 组件                   | 路径                                                          |
| -------------------- | ----------------------------------------------------------- |
| Azul Zulu JDK 25.0.1 | `/home/admin/toolchain/zulu25.30.17-ca-jdk25.0.1-linux_x64` |
| Maven 3.9.16         | `/home/admin/toolchain/apache-maven-3.9.16`                 |
| 本地仓库                 | `/home/admin/.m2/repository`                                |

编译命令（在服务器 `/home/admin/nm-account`）：

```bash
JAVA_HOME=/home/admin/toolchain/zulu25.30.17-ca-jdk25.0.1-linux_x64 \
MAVEN_OPTS="-Xmx512m -Xss512k" \
/home/admin/toolchain/apache-maven-3.9.16/bin/mvn -B \
  -Dmaven.repo.local=/home/admin/.m2/repository clean package -DskipTests
```

实测：首轮含依赖下载约 7 分钟（服务器 1.6G 内存 + zram，`-Xmx512m` 足够），BUILD SUCCESS。  
产物在 `nm-account-core/target/nm-core-1.0.0-SNAPSHOT.jar`，插件 jar 拷到 `plugins/` 后重启容器即可。  
注意：root 用户下 Maven 读的是 `/root/.m2/settings.xml`，镜像配置要么写到那里，要么显式 `-s` 指定。

## 十一、OAuth 回调地址跟随访问域名

插件设置新增 `dynamicRedirect`（默认开启）：

- 开启：回调地址 = 当前请求的 `scheme://host[:port]` + `/apis/oauth-register.api.halo.run/v1alpha1/callback`，  
  从 `https://c7.nmkangaroo.top:2907` 进来的访客验证后回到同一入口，不会被顶到公网域名。
- 关闭：始终使用设置里的固定 `redirectUri`。

配套两点必须到位：

1. 账号站 `oauth_client.redirect_uri` 支持**英文逗号分隔的多个地址**（白名单，命中任一即通过）：  
   `https://nmkangaroo.top/apis/.../callback,https://c7.nmkangaroo.top:2907/apis/.../callback`
2. 反向代理要透传带端口的 Host：  
   `proxy_set_header X-Forwarded-Host $http_host;`（只写 `Host $host` 会丢掉 `:2907`，回调端口变默认 443）

## 十二、友好错误页与注册 403 处理

### 12.1 账号站错误页

`nm-account-core` 新增 `FriendlyErrorController`（实现 Spring Boot 的 `ErrorController`，映射 `/error`）：

- 浏览器（`Accept` 含 `text/html`，或路径不是 `/api/**`）→ 返回与站点同风格的 HTML 卡片（404/403/401/5xx 各有文案、访问路径、时间）
- 接口（`/api/**` 或 `Accept: application/json`）→ 返回 `{success:false,status,error,path,trace?}`

坑位：`Map.of()` 不接受 null 值，`trace` 为空时必须用 `LinkedHashMap` 或先判空，否则 `/error` 自己会抛 NPE 变成 Tomcat 裸错误页。

### 12.2 Halo 注册提交 403

Halo 对 CSRF 校验失败 / 已登录状态下的注册提交会返回 `403 text/plain "Access Denied"`。  
插件在 `handleRegistrationSubmit` 里包了一层 `ServerHttpResponseDecorator`：命中 403 时改写为  
`303 → /signup?error=注册提交未通过校验，请刷新注册页后重试；若仍失败，请先退出博客登录状态`。

坑位（重要）：**Spring Framework 7 起 `HttpHeaders` 不再是可写 Map，`remove(Object)` 已被移除**，  
调用会抛 `NoSuchMethodError: java.util.List org.springframework.http.HttpHeaders.remove(java.lang.Object)`。  
Halo 2.27 用 Spring 7，所以改写响应时只能用 `set(...)` 覆盖，不能 `remove(...)` / `clear()`。

## 十三、Halo 插件在服务器上用 javac 远程构建

Gradle 构建在本机会受 `build/reports/problems/problems-report.html` 权限限制影响，服务器上也缺 Gradle/网络，  
因此可在服务器直接用 **javac + Halo 自带依赖** 构建（目录 `/home/admin/halo-build`）：

前置（一次性）：

```bash
# 依赖：直接从运行中的 Halo 容器取出，避免联网下载
docker cp 1Panel-halo-9HSz:/application/lib            /home/admin/halo-build/libs
docker cp 1Panel-halo-9HSz:/application/application.jar /home/admin/halo-build/halo.jar
unzip -q halo.jar -d halo-classes
# Lombok（需支持 JDK25 的 1.18.42；旧版在 JDK25 上会 ExceptionInInitializerError）
# JDK：/home/admin/toolchain/zulu21.54.201-ca-jdk21.0.13.1-linux_x64 （Halo/Gradle 用 21 最稳）
```

构建脚本（`/tmp/remote_build.sh`）关键点，缺一不可：

1. `javac -source 17 -target 17 -proc:full -processorpath lombok.jar -cp "libs/*:halo-classes:lombok.jar"`
2. 手工生成 **`META-INF/plugin-components.idx`**（Gradle 插件会自动生成，手写构建必须补，  
   否则插件能 start 但 `@Component` 全都不注册 —— 表现为门禁完全失效）
3. `jar cfm` 的 MANIFEST 必须带 **`Plugin-Main-Class: run.halo.app.plugin.BasePlugin`**
4. 运行期不要依赖 `org.springframework.data.domain.Sort`（`spring-data-commons` 不在 Halo 运行时依赖里，  
   会 `Failed to load class ...`），排序改用 `java.util.Comparator`
5. `console/`、`plugin.yaml`、`settings.yaml`、`extensions/` 从已有 jar 里取出一起打进新 jar

## 十四、注册流程最终实现（重要）

经过多轮排查，Halo 侧注册的**真正约束**是：

- 请求体**绝对不能读**：链上其它插件（auth-ui 等）可能已消费 body，我们 join 后再转发会让下游拿到空表单  
  （页面显示多个「不能为空」），还会破坏 CSRF（403 Access Denied）。
- 成功判定不要依赖响应状态码：站点其它插件（如验证码插件）可能在成功重定向之后把响应改成 403/500。  
  现在的做法是比较「注册前后最新的 Halo 用户」，出现新用户即视为成功，再写对照表。
- 对照表 `OAuthBinding` 字段：`spec.haloUsername` / `spec.oauthUserId` / `spec.oauthUsername` / `spec.boundAt`。


## 十五、回调 500 与 Console 菜单（坑位）

1. **OAuth 回调返回 500**：不要在对 `/apis/**` 的回调重定向里调用 `response.setComplete()`。
   它会提前提交响应使 headers 变为只读，外层 `CorsWebFilter` 的后置 CORS 处理对只读 headers
   `addAll` 抛 `UnsupportedOperationException`，Netty 以 500 回给浏览器。
   修复：只 `setStatusCode(303)` + `set(LOCATION)`，返回 `Mono.empty()`，交给 HttpWebHandlerAdapter 顶层统一提交。
   日志特征：`ReadOnlyHttpHeaders.addAll` / `DefaultCorsProcessor.process` / `already committed (303)`。

2. **Console「工具」菜单不显示**：`ui/src/index.ts` 的 definePlugin 路由要同时满足
   `parentName: "ToolsRoot"` 与 `meta.menu.group: "tool"`，缺 `group` 不会挂到工具分组。

3. **插件静态资源被 Cloudflare 缓存**：`/plugins/{name}/assets/**` 带 `cache-control: max-age=31536000`，
   CF 命中(HIT)后更新 bundle 不生效。Halo 用 `?v={version}` 作缓存键，**升 plugin.yaml 的
   `spec.version`（如 1.0.0→1.0.1）** 即可换缓存键（`?v=1.0.1` → cf-cache-status MISS）。

## 十六、门禁唯一性校验的正确写法（重要）

Reactor 里「判定 + 拒绝」的常见坑：拒绝分支返回 `Mono<Void>`（空），若外层再套
`.switchIfEmpty(放行逻辑)`，空结果会被当成「没有命中」而**继续放行**，表现为
「日志说拒绝了，账号却还是创建成功」。

正确写法（拒绝/通过两支都要返回一个「非空」信号再分支）：

```java
bindingService.findByIdentity(identity)
    .map(Optional::of)
    .defaultIfEmpty(Optional.empty())
    .flatMap(found -> found.isPresent()
        ? reject(exchange, found.get())   // Mono<Void> 空也没关系，因为没有 switchIfEmpty 兜底
        : allow(exchange));
```

另：`String.formatted()` 遇到模板里的 CSS `width:100%` 会抛
`UnknownFormatConversionException`，HTML 模板一律用占位符 + `replace`。

## 十七、授权端点错误页与客户端展示名

1. `/oauth/authorize`（GET/POST）的错误分支不再返回裸 JSON，而是卡片式 HTML 错误页：
   invalid_request（400 授权请求不完整）、invalid_client（400 无法识别这个应用）、
   unauthorized（401 登录状态已失效/已过期，含重新登录按钮并回跳授权页）。
2. 同意页的客户端展示名优先**从 Halo 站点读取**：按 redirect_uri 推导站点 origin，
   抓 `origin/rss.xml` 的频道 `<title>`（= Halo 站点名，如「2907基地」），缓存 10 分钟；
   失败回退 `oauth_client.client_name`，再回退 `client_id`。想换显示名可直接改 Halo 站点标题。
3. `invalid_client` 触发条件（排查入口）：`oauth_client` 表查不到该 client_id，
   或请求 redirect_uri 与登记值不完全一致 —— redirect_uri 为逗号分隔白名单、逐个精确匹配
   （协议/域名/端口/路径必须完全相同）。

## 十八、升级 Spring Boot 3.5 与覆盖 BOM 版本（坑位）

1. **只改 `<properties>` 里的 `tomcat.version` 不生效**：本项目用
   `dependencyManagement` **import** `spring-boot-dependencies`，BOM 内部的 `${tomcat.version}`
   在校验/解析时已用自身属性完成，父 POM 的同名属性影响不到它（只有继承
   `spring-boot-starter-parent` 时才生效）。
   正确做法：在 `dependencyManagement` 中**直接声明**具体 artifact 的 `<version>`，
   直接声明优先级高于 import：

   ```xml
   <dependency>
     <groupId>org.apache.tomcat.embed</groupId>
     <artifactId>tomcat-embed-core</artifactId>
     <version>${tomcat.override.version}</version>
   </dependency>
   ```

2. **jackson-annotations 不跟 2.x 主线同版本**：Spring Boot 3.5 带的是
   `jackson-annotations:2.21`（无 `2.21.7`），`jackson-module-parameter-names` 也没有
   `2.21.7` 发布。只覆盖 `jackson-core` / `jackson-databind` / `jackson-datatype-*` 即可，
   否则会因 artifact 不存在而 `Could not find artifact` 构建失败。

3. 验证升级结果，别只看 `BUILD SUCCESS`：

   ```bash
   unzip -l nm-account-core/target/nm-core-1.0.0-SNAPSHOT.jar \
     | grep -oE "(tomcat-embed-core|spring-webmvc|jackson-databind|postgresql|logback-core)-[0-9.]+\.jar"
   ```

4. Spring Boot 3.5 + Spring 6.2 在 JDK 25 运行镜像上工作正常（本次线上实测启动 15.5s）。

## 十九、安全加固相关的运行配置

| 配置/环境变量 | 默认值 | 说明 |
|---|---|---|
| `INIT_ADMIN_PASSWORD` | 空 | 空库引导管理员的初始密码；不设则生成随机密码打印到日志 |
| `INIT_ADMIN_USER` | `admin` | 同上，账号名 |
| `APP_SECRET` | 空 | 配置加密主密钥；设置后不再使用密钥文件 |
| `APP_DATA_DIR` | `./data` | 密钥文件目录（容器内 `/app` 为工作目录，即 `/app/data`） |
| `COOKIE_SECURE` | `true` | 会话 Cookie 的 `Secure` 标记，本地 http 调试可设 `false` |

- `data/secret.key` 是 Turnstile secret 等密文的解密密钥，**必须随备份保留**；
  丢失后需在管理后台重新保存一次相关 secret（旧密文无法恢复）。
- 登录失败限流：同 IP + 用户名维度，连续失败达到阈值即锁定（`429` + `Retry-After`）。
  **阈值、锁定时长、计数窗口均可在管理后台「安全设置 → 登录失败限流」中修改**
  （存于 `nm_setting` 的 `security.login.max-failures` / `lock-minutes` / `window-minutes`，
  读取带 10 秒缓存，修改后约 10 秒生效，无需重启；越界值会被夹到合法区间）。
  单实例内存实现，多实例部署需换共享存储。
- **HSTS 不在应用内下发**，由反向代理统一添加，例如 Nginx：

  ```nginx
  add_header Strict-Transport-Security "max-age=31536000; includeSubDomains" always;
  ```

  这样便于在灰度/回滚时从边缘统一关闭（应用内下发一旦被浏览器缓存，回滚成本很高）。
- 依赖漏洞扫描（本地手工可跑）：

  ```bash
  python3 scripts/osv_scan.py --jar nm-account-core/target/nm-core-1.0.0-SNAPSHOT.jar --fail-on HIGH
  ```

  豁免必须写进 `.osv-allowlist.json` 并注明「为何不可达 + 何时失效」。

## 二十、GitHub Actions CI

`.github/workflows/ci.yml` 三个 job：

1. **account**：JDK 17 + Maven 缓存，`mvn -DskipTests package`，产出 core 与三个插件 jar。
2. **halo-plugin**：JDK 21 + Gradle，`./gradlew build -x test`（Gradle 内部会下载 Node 22 并
   `npm install` + `vite build`）。仓库已包含 `gradle-wrapper.jar`，`.gitignore` 用
   `!**/gradle/wrapper/gradle-wrapper.jar` 显式放行（单写 `!gradle/...` 匹配不到嵌套路径）。
3. **security**：下载 core jar 后跑 `scripts/osv_scan.py`，`--fail-on HIGH` 阻断构建，
   报告作为 artifact 保留 30 天。

## 二十一、部署同步的致命细节：不要删 `data/`

`data/secret.key` 是配置加密（`*.secret`，如 Turnstile Secret key）的解密密钥。
它**不在版本库里**、只存在于服务器上，因此任何「把本地目录镜像到服务器」的操作一旦带了
`--delete` 且没排除 `data/`，就会把密钥删掉；进程重启后会生成**新**密钥，
旧密文全部解不开，且**无法恢复**（AES-GCM 没有后门）。

真实事故（2026-11-23）：本地 `rsync -r --delete` 同步源码时未排除 `data/`，
导致 Turnstile 的 Secret key 密文永久失效，只能到 Cloudflare 控制台取回明文重新填写。

**安全同步命令（务必照抄）**

```bash
rsync -r --delete \
  --exclude 'target/' --exclude '.git/' --exclude '.workbuddy/' \
  --exclude '.maven/' --exclude 'plugins/*.jar' \
  --exclude 'data/' \
  ./ root@HOST:/home/admin/nm-account/
```

**应用侧的自我保护**（已实现，见 `DatabaseInitializer` / `SecretCipherImpl`）

1. `SecretCipher.decrypt()` 解密失败返回哨兵值 `!decrypt-failed!`，**不返回空串** ——
   空串在业务上表示「管理员主动清空」，会把原密文覆盖掉。
2. 启动时校验所有密文能否解开，解开失败会打印 ERROR 横幅并列出受影响键。
3. 管理后台读到哨兵值时显示红色提示，且**在未重新填写前拒绝提交**，
   避免把无法解密误当成清空。
4. 插件侧把哨兵值视为「未配置」：Turnstile 守卫自动降级为放行，
   不会拿哨兵值去 `siteverify` 导致全员注册失败。

**备份建议**：把 `data/secret.key` 纳入服务器定期备份，或改用 `APP_SECRET` 环境变量
（`SECRET` 存在编排配置里，与代码目录分离，天然不会被同步删除）。

## 二十二、插件拆分后的构建与部署

插件实现已迁到独立仓库 `NanmoWeb/nm-account-plugins`（SDK + OAuth + 注册 + Turnstile），
本仓库只保留宿主与契约（`nm-account-plugin-api`）。

**构建顺序**

```bash
# 1) 宿主（含契约）
cd nm-account && mvn -DskipTests package

# 2) 插件（独立仓库，自带同源 sdk 副本，可单独构建）
cd nm-account-plugins && mvn -DskipTests package
#   oauth/target/nm-plugin-oauth-1.3.0.jar
#   register/target/nm-plugin-register-1.8.0.jar
#   captcha/target/nm-plugin-captcha-2.2.0.jar
#   pilot/target/nm-plugin-pilot-1.0.0.jar
```

**部署**：把四个 jar 放进宿主 `plugins/`（先删旧的 `nm-plugin-*.jar`，避免新旧同存时
`ServiceLoader` 加载到旧版本），然后重启宿主。插件版本可在管理后台「插件管理」或
`GET /api/plugins` 核对。

**契约（sdk）同步**：`nm-account-plugins/sdk/` 是 `nm-account-plugin-api` 的同源副本，
两边改动需执行 `./scripts/sync-sdk.sh ../nm-account` 保持一致；签名不一致会导致运行时
`AbstractMethodError`。

## 二十三、两个 OAuth 实现坑位（PKCE/OIDC 期间踩到）

1. **不要用 `request.body(String.class)` 读表单**。
   在 Spring MVC 函数式端点里，`application/x-www-form-urlencoded` 的请求体经
   `body(String.class)` 读出来可能被截断（实测 181 字节的 body 少了尾部 8 个字符，
   导致 `code_verifier` 校验永远失败）。正确做法是 `request.param("xxx")`，
   Spring 会把查询串与表单体合并进参数表。
2. **密钥入库时注意 Base64 变体**。
   JWK 输出必须用 **base64url**（`-`/`_`、无 padding），而 PKCS#8/X.509 落库用
   **标准 Base64** 更省事；两者混用会抛 `Illegal base64 character 5f`。
   读取时兼容两种编码即可平滑升级。

## 二十四、学籍号注册与花名册维护

**学籍号** 完整 19 位 = `31010420083`(11) + 级数(4) + **全班顺次序号**(4)；
**注册页只采集后六位**（级数后两位 + 顺次序号，如 `260001`），其余由服务端按配置补全：

- 级数 + 3 = 借书证届数（2026 级 → 2029 届）；
- 末四位是顺次序号：学号 `0101` 对应 `0001`，按「班号升序 → 女生 01–50 → 男生 51–99」连续编号；
  注意学号段与性别对应关系：**01–50 为女生、51–99 为男生**（每班女生 ≤ 50、男生 ≤ 49）；
  号段划分固定不改，因此男生（296 人）显著多于女生（191 人），男生学号主要在 51–80；
- 服务端用花名册 `nm_class_roster` 把顺次序号反查成（班级, 班内序号, 性别），
  再派生 8 位学号（届数+班+序号，即借书证号去掉校验位）作为业务主键；
- 注册时选择的性别必须与反查结果一致，否则拒绝；
- 任何证件号校验失败都只返回「卡号错误」，不暴露具体原因（防枚举）。

**年度切换**（以 2027 级为例）

1. 配置项：`plugins.register.cohort` 改为 `2030`（= 2027 + 3）；
   `plugins.register.student-prefix` 若学籍号前缀变化则一并改
   （也可用 `REGISTER_COHORT` / `REGISTER_STUDENT_PREFIX` 环境变量覆盖）；
2. 花名册：插入新级数各班人数，**不填则该级无法用学籍号注册**（会提示改用借书证号）：

   ```sql
   INSERT INTO nm_class_roster(grade_year, class_no, male_count, female_count) VALUES
     (2027, 1, 22, 30), (2027, 2, 21, 29) /* … 10 个班 */;
   ```

3. 重启宿主。旧届数花名册可保留，仅新注册按新配置校验。

**性别口径迁移**：`DatabaseInitializer` 含一次性迁移（标记位
`migration.roster_gender_mapping_20261125`），把既有花名册的男女人数交换一次，
使 01–50 段与女生、51–99 段与男生对应；迁移后号段与各班人数不变。

**当年人数调整**（学生转入转出）：

```sql
UPDATE nm_class_roster SET male_count = 24 WHERE grade_year = 2026 AND class_no = 1;
```

> 人数一变，之后所有学籍号的顺次序号→学号映射都会跟着变（因为顺次序号是连续编的），
> 因此**花名册应在开学核定后尽早固定**；已注册账号的 `student_no` 不回溯修改。
> 若需人工补录账号，管理后台「创建账号」不填学号/性别字段即可。

**自检 SQL**：查看某级各班人数与派生区间

```sql
SELECT class_no, male_count, female_count,
       sum(male_count + female_count) OVER (ORDER BY class_no) AS cumulative
FROM nm_class_roster WHERE grade_year = 2026 ORDER BY class_no;
```

## 二十五、前端结构（Vue 3，自托管运行时）

`register.html` 与 `admin.html` 用 **Vue 3** 实现，但没有打包步骤：

| 文件 | 作用 |
|---|---|
| `static/vendor/vue.runtime.global.prod.js` | 自托管的 Vue 3 运行时构建（v3.5.x，约 112KB） |
| `static/js/register-app.js` | 注册页应用（`h()` 渲染函数） |
| `static/js/admin-app.js` | 管理后台应用（用户/插件/安全设置 + 列显示控制） |
| `static/app.js` | 共享工具：`fetchMe` / `initNavbar` / `showMsg` / `toast` |

**为什么用运行时构建 + 渲染函数**：安全响应头里的 CSP 没有 `unsafe-eval`，
而 Vue 的模板字符串需要在浏览器里编译（用到 `new Function`）。改用 `h()` 后不需要编译，
CSP 保持严格。若以后要写模板，必须改成构建期预编译，不要直接放宽 CSP。

**列显示控制**：管理后台「用户管理」上方有「显示列」勾选条，8 列（ID/用户名/真实姓名/学号/
性别/角色/注册时间/操作）均可隐藏，偏好写入 `localStorage` 的 `nm.admin.userColumns`；
至少保留一列。

**升级 Vue**：直接用新版本同名文件覆盖 `vendor/vue.runtime.global.prod.js`
（从 `https://cdn.jsdelivr.net/npm/vue@3/dist/vue.runtime.global.prod.js` 获取），
重启宿主即可，无需重新构建前端。

## 二十六、静态资源缓存（Cloudflare）

`style.css` / `app.js` / `js/*.js` / `vendor/*.js` 会被 Cloudflare 按扩展名长期缓存，
改了文件但**不换 URL**时，浏览器仍会拿到旧版本（源站已是新代码、经 CF 仍是旧的）。

约定：改动前端资源时同步提升页面里的版本参数（当前 `?v=20261125-1`）：

```html
<link rel="stylesheet" href="/style.css?v=20261125-1">
<script src="/app.js?v=20261125-1"></script>
<script src="/vendor/vue.runtime.global.prod.js?v=20261125-1"></script>
<script src="/js/admin-app.js?v=20261125-1"></script>
```

排查方法：对比源站与 CF 返回的内容是否一致

```bash
curl -s -H "Host: user.nmkangaroo.top" http://127.0.0.1:6666/js/admin-app.js | grep -c 关键词
curl -s https://user.nmkangaroo.top/js/admin-app.js | grep -c 关键词
```

## 二十七、人机验证（Turnstile / Cap）

插件 `captcha`（原 `turnstile`，v2.0.0）负责注册页的人机验证，提供商在管理后台「安全设置 → 人机验证」切换。

**配置键（`nm_setting`）**

| 键 | 说明 |
|---|---|
| `captcha.provider` | `turnstile` / `cap` / `none` |
| `captcha.turnstile.sitekey` | Turnstile 公开 sitekey（下发前端） |
| `captcha.turnstile.secret` | Turnstile 密钥（加密存储，仅服务端校验） |
| `captcha.cap.endpoint` | Cap 服务地址，如 `/cap/AbCd1234/` |
| `captcha.cap.secret` | Cap 密钥（加密存储） |

`.secret` 结尾的键由 `SecretCipher` 自动加密存储，接口返回时解密（解密失败返回哨兵值）。

**1.x 兼容**：旧键 `turnstile.sitekey` / `turnstile.secret` 仍可读。若未配置
`captcha.provider`，旧键齐全时自动按 Turnstile 启用；管理后台保存一次即写入新键。

**Cap 部署要求（只引核心库，无需完整后端）**

- 前端只加载自托管的核心库：`static/vendor/cap/cap-widget.js` + `cap_wasm_bg.wasm` + `hashwx.wasm`
  （通过 `window.CAP_CUSTOM_WASM_URL` / `CAP_CUSTOM_HASHWX_URL` 指向本地文件）；
- 挑战签发/兑换（`/challenge`、`/redeem`）与 `siteverify` 由**外部 Cap 实例**提供，
  本仓库不实现这套后端；
- 该实例必须**与站点同源**（建议 nginx 反代到 `/cap/<siteKey>/`），因为 CSP 是
  `connect-src 'self'`，跨域会被浏览器拦截；
- `script-src` 增加了 `'wasm-unsafe-eval'`（Cap 的核心库用 WebAssembly 做工作量证明，
  只放开 wasm 编译，不等于放开 `eval`）。

**排查**：`GET /api/captcha/config` 应返回 `{"enabled":true,"provider":"cap","capEndpoint":"..."}`；
浏览器控制台若报 CSP，先确认地址是否同源。

## 二十八、升级 Spring Boot 4.2（从 3.5.16）

1. **starter 更名**：`spring-boot-starter-web` → **`spring-boot-starter-webmvc`**（Boot 4 按模块拆分 starter），
   `spring-boot-starter-jdbc` 不变；`spring-boot-maven-plugin` 版本随 `${spring-boot.version}`。
2. **唯一编译错误**：`ErrorController` 换了包 —— `org.springframework.boot.web.servlet.error.ErrorController`
   → **`org.springframework.boot.webmvc.error.ErrorController`**（`FriendlyErrorController` 已改）。
   `org.springframework.boot.context.properties.bind.Binder` 仍在 `spring-boot` 核心包里，无需改。
3. **默认 JSON 换成 Jackson 3**（`tools.jackson.*`，注解仍是 `com.fasterxml.jackson.annotation.*`）。
   本项目的 JSON 均为 `Map` / `List` / record，不需要改代码；插件仓库已同步升级：
   `nm-account-plugins` 父 POM 切到 Boot 4.2.1，`captcha` 插件从 Jackson 2 迁到 Jackson 3
   （`tools.jackson.databind.json.JsonMapper` / `tools.jackson.databind.JsonNode`，版本 2.2.0）。
   宿主因此**不再**保留 Jackson 2 运行期依赖；**2.1.0 及以前**的旧 `captcha` / `turnstile` jar 不可再直接用，
   部署时务必先删旧 jar 再放 2.2.0（`oauth` / `register` 不依赖 Jackson，重新编译后版本号不变）。
4. **Jackson 3 默认值变化**：对象属性按字母序输出、`java.util.Date` / `Timestamp` 改输出 ISO-8601 字符串
   （Boot 3 下 `created_at` 本就是 ISO 字符串，前端 `replace('T',' ')` 逻辑不变）。
   `FAIL_ON_UNKNOWN_PROPERTIES` 默认关闭，多余字段不再报 400。若需贴近 Boot 3 行为可设
   `spring.jackson.use-jackson2-defaults: true`（本次未设，按新默认值验证通过）。
5. **BOM 覆盖全部作废**：Boot 4.2.1 自带 Tomcat 11.0.30 / Spring 7.1.1 / Spring Security 7.2.1 /
   PostgreSQL 42.7.15 / Jackson 3.1.9（Jackson 2 为 2.21.9）/ Log4j API 2.26.1，均为上游最新补丁版，
   父 POM 已删掉原来的 `tomcat.override.version` 等 5 组覆盖，只保留「如何显式覆盖」的注释说明。
   注意 Tomcat 已是 **11.x**，不要再把 10.1.x 的覆盖版本贴回来（会把 Servlet 容器降级到不兼容版本）。
6. **依赖漏洞**：`python3 scripts/osv_scan.py --jar nm-account-core/target/nm-core-1.0.0-SNAPSHOT.jar --fail-on HIGH`
   对 46 个运行时依赖扫描为 **0 条记录**，`.osv-allowlist.json` 原有 7 条豁免（全是 3.5 / 6.2 分支旧版）
   已全部清空。
7. **验证方式**：本机无 PostgreSQL 时可用 podman 起 `postgres:16-alpine`（国内直连 Docker Hub 不通，
   用镜像源 `docker.m.daocloud.io/library/postgres:16-alpine`），宿主 `DB_PORT=15432` 指向它，
   实测启动 10.6s、3 个旧插件（oauth / register / turnstile）全部加载、5 条路由正常，
   `/api/login`、`/api/me`、`/api/admin/users`、`/api/registration/status`、404 页与静态资源均正常。
8. 插件仓库（`nm-account-plugins`）已同步升级到 Boot 4.2.1：`captcha` 2.2.0 换 Jackson 3，
   `sdk/` 已用 `./scripts/sync-sdk.sh ../nm-account` 补齐 `AccountProvisioner` / `SessionAuth` 契约。
   宿主已删除临时的 Jackson 2 运行期依赖，旧插件 jar 必须先换新。
9. **线上构建与部署（远程执行，2027-01-02 实操）**：线上部署目录位于部署服务器（远程操作经
   远程执行通道完成，不依赖本地网络直连）。容器 `NMAccount` 用 `--network host` 运行
   `java -jar nm-account-core/target/nm-core-1.0.0-SNAPSHOT.jar --server.address=127.0.0.1 --server.port=6666`，
   由本机反向代理对外暴露域名，数据库为宿主机 5432 上的 1Panel PostgreSQL。服务器可直连 GitHub 与
   Maven Central，两个仓库均为 public，可直接在服务器上拉源码构建：

   ```bash
   mkdir -p /tmp/build && cd /tmp/build
   git clone --depth 1 https://github.com/NanmoWeb/nm-account.git nm-account-src
   git clone --depth 1 https://github.com/NanmoWeb/nm-account-plugins.git plugins-src
   docker pull maven:3.9.9-eclipse-temurin-17
   # 构建插件（每次只跑一个 maven 容器，小内存机器加 -Xmx512m）
   docker run --rm -v /tmp/build/plugins-src:/src -w /src -v /tmp/build/m2:/root/.m2 \
     -e MAVEN_OPTS="-Xmx512m -Xss512m" maven:3.9.9-eclipse-temurin-17 mvn -q -B -ntp -DskipTests package
   # 构建宿主
   docker run --rm -v /tmp/build/nm-account-src:/src -w /src -v /tmp/build/m2:/root/.m2 \
     -e MAVEN_OPTS="-Xmx512m -Xss512m" maven:3.9.9-eclipse-temurin-17 mvn -q -B -ntp -DskipTests package
   ```

   部署：先备份当前 core jar 与全部 `plugins/*.jar` 到 `.backup-<时间>-<说明>/`；源码用 tar 同步并
   **排除** `.git data .env .dbpass .admin-password plugins */target .backup-*`（漏了会删掉
   `data/secret.key` / `.env`）；新 core jar 先 `install` 成同目录临时名再 `mv` 原子替换
   （直接覆写会截断正在运行 JVM 打开的旧 inode）；`plugins/` 先删旧 `nm-plugin-*.jar` 再放新 jar
   （四个插件：oauth / register / captcha / pilot）；最后 `docker restart NMAccount`。
   验证：`docker logs` 应见 Boot 4.2.1 + 4 个插件共 18 条路由；`curl 127.0.0.1:6666/api/plugins`
   与经反代域名核对版本号；再测 `/api/captcha/cap/challenge`、`/api/captcha/cap/redeem`（含非法 JSON，
   验证 Jackson 3 读 JSON 路径）、各页面与安全响应头。本次实测启动约 4s，日志 0 ERROR。
