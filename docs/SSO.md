# SSO 接入配置说明（OAuth 2.0 授权码模式）

本文面向**要把自有系统接入账号站（NM Account）做单点登录**的开发者/运维。
账号站在此处扮演 **OAuth 2.0 授权服务器（IdP）**，你的系统是**客户端（SP/RP）**。

- 身份提供方（IdP）：`https://user.nmkangaroo.top`
- 参考实现（可直接对照阅读）：Halo 注册门禁插件
  <https://github.com/NanmoWeb/halo-plugin-oauth-register>

---

## 目录

1. [能力边界（先读）](#1-能力边界先读)
2. [接入总览](#2-接入总览)
3. [第一步：登记客户端](#3-第一步登记客户端)
4. [第二步：发起授权](#4-第二步发起授权)
5. [第三步：处理回调](#5-第三步处理回调)
6. [第四步：换取访问令牌](#6-第四步换取访问令牌)
7. [第五步：获取用户信息](#7-第五步获取用户信息)
8. [端点契约汇总](#8-端点契约汇总)
9. [错误码与排错](#9-错误码与排错)
10. [多入口 / 多回调场景](#10-多入口--多回调场景)
11. [安全清单](#11-安全清单)
12. [附：最小实现骨架](#12-附最小实现骨架)

---

## 1. 能力边界（先读）

| 项目 | 现状 | 说明 |
|---|---|---|
| 授权模式 | ✅ `authorization_code` | 唯一支持的模式 |
| PKCE | ❌ 不支持 | 不要发送 `code_challenge`，会被忽略 |
| `client_secret` 传递 | ✅ `client_secret_post` | 放在表单体里；**不支持** HTTP Basic |
| `scope` | ⚠️ 固定 `read` | 请求其他 scope 不会报错，但令牌返回的仍是 `read` |
| refresh token | ❌ 不支持 | 令牌过期需重新走授权 |
| OIDC / `id_token` | ❌ 不支持 | 没有 `/oauth/jwks`、`/.well-known/openid-configuration` |
| 单点登出（SLO） | ❌ 不支持 | 账号站登出不影响已签发的访问令牌 |
| 令牌校验方式 | 内省式 | 调 `/oauth/userinfo` 换取用户信息（无 JWT 签名可本地验签） |

> 结论：它适合做「判断这个人是谁」的登录入口，不适合作为需要本地验签、离线校验的
> OIDC 身份源。若你的框架强依赖 OIDC discovery，请在适配层屏蔽。

---

## 2. 接入总览

```
你的系统(SP)                浏览器                  账号站(IdP)
    │                          │                        │
    │ 1. 用户点击「用 NM 账号登录」                        │
    ├─────────────────────────>│                        │
    │ 302 → /oauth/authorize?client_id&redirect_uri&state │
    │                          ├───────────────────────>│
    │                          │      2. 未登录 → 307 /login.html?redirect=…
    │                          │<───────────────────────┤
    │                          │      3. 登录 + 授权确认页（Google 风格）
    │                          ├───────────────────────>│
    │                          │  4. 303 → redirect_uri?code=…&state=…
    │                          │<───────────────────────┤
    │ 5. 回调（校验 state）      │                        │
    │<─────────────────────────┤                        │
    │ 6. POST /oauth/token  (code + client_id + secret)   │
    ├────────────────────────────────────────────────────>│
    │ 7. {access_token, token_type, expires_in, scope}    │
    │<────────────────────────────────────────────────────┤
    │ 8. GET /oauth/userinfo  (Bearer)                    │
    ├────────────────────────────────────────────────────>│
    │ 9. {id, username, email, real_name}                 │
    │<────────────────────────────────────────────────────┤
    │ 10. 建立本地会话（按 username 绑定本地账号）           │
```

要点：

- **授权码 10 分钟有效、一次性**，换取令牌后立即从库中删除。
- 授权端点**必须**拿到 `redirect_uri` 且与登记值**逐字符完全一致**。
- 回调必须是 `303 See Other` 跳回（服务端已如此实现），你的回调端点只处理 **GET**。

---

## 3. 第一步：登记客户端

目前没有「客户端自助注册」页面，需在账号站数据库的 `oauth_client` 表登记一条记录。

### 3.1 生成 `client_secret` 的 BCrypt 散列

`oauth_client.client_secret` 存的是 **BCrypt 散列**，不是明文。生成方式（任选其一）：

```bash
# 推荐：借用 httpd 镜像的 htpasswd（输出 $2y$，Spring 的 BCryptPasswordEncoder 可校验）
docker run --rm httpd:2.4-alpine htpasswd -bnBC 10 "" '你的明文密钥' | tr -d ':\n'
# 输出示例：$2y$10$Q0m8k...（整串复制，注意不要带换行）
```

```java
// 或在 Java 里生成
new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode("你的明文密钥");
```

> 散列**不可逆**：明文密钥请自行保存到密码管理器，丢失只能重新生成并覆盖该字段。

### 3.2 写入登记记录

```sql
INSERT INTO oauth_client (client_id, client_secret, redirect_uri, client_name)
VALUES (
  'my-app',                                        -- 客户端标识，全局唯一
  '$2y$10$Q0m8k...',                               -- 上一步生成的 BCrypt 散列
  'https://my-app.example.com/sso/callback',       -- 回调地址（可逗号分隔多个）
  '我的应用'                                        -- 展示名（可留空，届时回退 client_id）
);
```

字段说明：

| 字段 | 约束 | 说明 |
|---|---|---|
| `client_id` | 主键，`VARCHAR(64)` | 授权请求中携带 |
| `client_secret` | `VARCHAR(128)` | **BCrypt 散列** |
| `redirect_uri` | `VARCHAR(256)` | 英文逗号分隔多个；每项精确匹配（协议/域名/端口/路径全部一致） |
| `client_name` | `VARCHAR(128)` | 兜底展示名。授权页优先显示**从你站点 RSS 读取的站点标题**（见 3.3） |

### 3.3 授权页显示的应用名从哪来

授权确认页的「『X』希望获取您的 NM Account 账号信息」中，`X` 的取值顺序：

1. 用 `redirect_uri` 推导你的站点 origin，抓取 `origin/rss.xml` 的频道 `<title>`（缓存 10 分钟）；
2. 读不到 → `oauth_client.client_name`；
3. 再读不到 → `client_id`。

也就是说，**改你站点的 RSS 标题，就能改授权页上显示的名字**，无需改库。

### 3.4 修改与下线

```sql
-- 轮换密钥（先改库再更新应用配置，避免服务中断）
UPDATE oauth_client SET client_secret = '<新散列>' WHERE client_id = 'my-app';

-- 下线客户端（已签发令牌仍有效，需另行清理）
DELETE FROM oauth_client WHERE client_id = 'my-app';
DELETE FROM oauth_access_token WHERE client_id = 'my-app';
```

---

## 4. 第二步：发起授权

把用户浏览器**重定向**到：

```
GET https://user.nmkangaroo.top/oauth/authorize
      ?client_id=my-app
      &redirect_uri=https%3A%2F%2Fmy-app.example.com%2Fsso%2Fcallback
      &response_type=code
      &state=<随机防 CSRF 值>
```

| 参数 | 必填 | 说明 |
|---|---|---|
| `client_id` | ✅ | 登记值 |
| `redirect_uri` | ✅ | 必须与登记值之一完全一致（含端口、末尾斜杠） |
| `response_type` | ✅ | 固定 `code` |
| `state` | 建议 ✅ | 原样回传；建议 32 字节随机串并存进会话 |

服务端行为：

- 未登录 → `307` 到 `/login.html?redirect=<当前授权请求>`；登录成功后自动回到授权页。
- 已登录 → 直接渲染确认页（HTML）。
- `client_id` 未登记 / `redirect_uri` 不匹配 → `400` + 可读 HTML 错误页「无法识别这个应用」。
- 缺少必填参数 → `400` + 「授权请求不完整」。

> 授权页的账号下拉框支持「登录其他账号」：会先 `POST /api/logout` 清会话，再回登录页。

---

## 5. 第三步：处理回调

用户点「允许」后，浏览器被 `303` 重定向到：

```
https://my-app.example.com/sso/callback?code=<一次性授权码>&state=<你传入的 state>
```

用户点「取消」则：

```
https://my-app.example.com/sso/callback?error=access_denied&state=<state>
```

回调端点必须做的事：

1. **校验 `state`** 与会话中保存的值严格一致，否则拒绝（防 CSRF/串码）。
2. 存在 `error` → 当作「用户取消」处理，不要继续换令牌。
3. 校验 `code` 存在且未使用过（授权码一次性，重复使用会得到 `invalid_grant`）。
4. 立刻用 `code` 换令牌（见下一步），**不要**把 `code` 存库或写进日志。
5. 回调只接受 **GET**。若你的框架对 POST 也挂了路由，注意区分。

---

## 6. 第四步：换取访问令牌

```
POST https://user.nmkangaroo.top/oauth/token
Content-Type: application/x-www-form-urlencoded

grant_type=authorization_code
&code=<上一步的 code>
&client_id=my-app
&client_secret=<你的明文密钥>
&redirect_uri=https%3A%2F%2Fmy-app.example.com%2Fsso%2Fcallback
```

**成功** `200`：

```json
{
  "access_token": "9f2c…（32 位十六进制）",
  "token_type": "Bearer",
  "expires_in": 7200,
  "scope": "read"
}
```

注意事项：

- `redirect_uri` 必须与授权阶段**完全一致**，否则 `400 invalid_grant`（`error_description: redirect_uri 不匹配`）。
- 令牌有效期由 `plugins.oauth-server.token-ttl-hours` 决定（默认 2 小时）。
- 令牌是**不透明随机串**（非 JWT），只能通过 `/oauth/userinfo` 使用，不可本地解析。
- 服务端**不提供** refresh token：过期后重新走授权流程。

---

## 7. 第五步：获取用户信息

```
GET https://user.nmkangaroo.top/oauth/userinfo
Authorization: Bearer <access_token>
```

**成功** `200`（字段为数据库列名，`snake_case`）：

```json
{
  "id": 12,
  "username": "zhangsan",
  "email": null,
  "real_name": "张三"
}
```

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | number | 账号站用户主键，**建议作为绑定键**（`username` 虽唯一但可改名） |
| `username` | string | 登录名 |
| `email` | string \| null | 注册时未强制填写，可能为 `null` |
| `real_name` | string | 真实姓名 |

绑定建议：

- 以 `id` 作为唯一关联键，保存 `(account_id → local_user)` 映射。
- 若业务要求「一个账号站账号只能注册一个本地账号」，请在**授权回调处**就查映射并拦截，
  而不是等到用户填完表单再拒绝 —— 否则用户会经历一次无效填表。
  Halo 插件即按此实现：回调阶段查不到冲突才发临时票据。

---

## 8. 端点契约汇总

| 端点 | 方法 | 认证 | 成功 | 主要失败 |
|---|---|---|---|---|
| `/oauth/authorize` | GET | 浏览器会话 | `200` 确认页 / `307` 跳登录 | `400` invalid_request / `400` 无法识别这个应用 |
| `/oauth/authorize` | POST | 浏览器会话 | `303` 回跳带 `code` | `401` 登录状态已过期；`action≠approve` → `303` 带 `error=access_denied` |
| `/oauth/token` | POST | `client_secret_post` | `200` 令牌 JSON | `400` unsupported_grant_type / `401` invalid_client / `400` invalid_grant |
| `/oauth/userinfo` | GET | Bearer | `200` 用户 JSON | `401` invalid_token |

响应差异须知：

- `/oauth/token` 与 `/oauth/userinfo` 的错误体是 **JSON**：`{"error": "...", "error_description": "..."}`。
- `/oauth/authorize`（GET/POST）的错误是**HTML 错误页**（面向人），不要用 JSON 解析器处理。
  自动化测试请只断言状态码。

---

## 9. 错误码与排错

| 现象 | 根因 | 处理 |
|---|---|---|
| `400` 页面「无法识别这个应用」 | `client_id` 未登记，或 `redirect_uri` 与登记值不一致 | 逐字符比对（协议、域名、端口、路径、末尾斜杠）；确认没有多余空格 |
| 跳转登录页后又回到登录页 | 授权请求里 `redirect_uri` 未做 URL 编码，参数被截断 | 对 `redirect_uri`、`state` 全部 `encodeURIComponent` |
| `401` 「登录状态已过期」 | 打开授权页到点确认之间会话失效 | 正常现象，让用户重新登录即可（页面已带「重新登录」按钮） |
| `401 invalid_client` | `client_secret` 明文与库里散列不匹配 | 确认库里存的是 BCrypt 散列、应用侧配置的是明文；注意别把散列当明文填进配置 |
| `400 invalid_grant` | `code` 过期（>10 分钟）、已用过、或 `redirect_uri` 与授权阶段不同 | 重新发起授权；保证两阶段 `redirect_uri` 完全一致 |
| `400 unsupported_grant_type` | `grant_type` 不是 `authorization_code` 或缺 `code` | 检查表单体编码与字段名 |
| `401 invalid_token` | 令牌过期/拼错/带了多余空格 | 重新授权；注意 `Bearer ` 后只有一个空格 |
| 回调返回 404 或空白 | 回调地址只接受 GET，但浏览器重放了 POST | 服务端已用 `303`；若你自建客户端，务必用 303 而非 307 |
| 授权页显示的是 `client_id` 而不是应用名 | 你的站点 RSS 不可达且 `client_name` 为空 | 填 `client_name`，或让 `origin/rss.xml` 可访问 |

---

## 10. 多入口 / 多回调场景

同一应用若通过多个域名/端口访问（例如同时有公网域名和运维端口），有两种做法：

**方案 A：登记逗号分隔的多个回调（推荐）**

```sql
UPDATE oauth_client
SET redirect_uri = 'https://a.example.com/cb,https://b.example.com:8443/cb'
WHERE client_id = 'my-app';
```

授权请求里传哪一个就匹配哪一个，逐个精确匹配，支持任意多个。

**方案 B：运行时按入口动态拼回调**

客户端根据当前请求的 `Host` 动态生成 `redirect_uri`（Halo 插件默认如此），
前提是该入口**已在白名单内**。注意经反向代理时要用 `X-Forwarded-Host` 而不是原始 `Host`，
否则会退化成内部地址。

> 若你的应用在反向代理后面需自行渲染 OAuth 授权页（非本仓库场景），
> 记得透传 `X-Forwarded-Proto/Host`，否则生成的跳转地址会是 http 或内网域名。

---

## 11. 安全清单

- [ ] 全程 HTTPS；Cookie 使用 `Secure`（本服务默认已开）。
- [ ] `state` 用密码学随机数（≥ 16 字节），与用户会话绑定，回调时一次性校验后作废。
- [ ] `client_secret` 只存在服务端配置/环境变量，**绝不**下发到浏览器或写进前端 bundle。
- [ ] 回调地址在白名单里精确登记，不使用通配符或路径前缀匹配。
- [ ] 记录登录审计（时间、`id`、IP、UA），异常时便于追溯。
- [ ] 账号绑定用 `id`；若用 `username`，需考虑改名场景下的失效策略。
- [ ] 明确告知用户授权范围：当前仅读取基础资料（`read`）。
- [ ] 令牌按最短必要时间缓存，过期即重新授权；不要长期落库明文令牌。

---

## 12. 附：最小实现骨架

以 Node.js（Express）为例，演示完整链路；其他语言按同样的四步实现即可。

```js
const express = require('express');
const crypto = require('crypto');
const app = express();

const IDP = 'https://user.nmkangaroo.top';
const CLIENT_ID = 'my-app';
const CLIENT_SECRET = process.env.NM_CLIENT_SECRET;   // 明文，来自密码管理器
const REDIRECT_URI = 'https://my-app.example.com/sso/callback';

// 1) 发起登录
app.get('/sso/login', (req, res) => {
  const state = crypto.randomBytes(24).toString('hex');
  req.session.oauthState = state;                     // 存会话
  const url = `${IDP}/oauth/authorize?` + new URLSearchParams({
    client_id: CLIENT_ID,
    redirect_uri: REDIRECT_URI,
    response_type: 'code',
    state,
  });
  res.redirect(url);
});

// 2) 回调：校验 state → 换令牌 → 取用户信息 → 建本地会话
app.get('/sso/callback', async (req, res) => {
  const { code, state, error } = req.query;
  if (error) return res.status(400).send('用户取消了授权');
  if (!state || state !== req.session.oauthState) return res.status(400).send('state 校验失败');
  delete req.session.oauthState;

  const tokenResp = await fetch(`${IDP}/oauth/token`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({
      grant_type: 'authorization_code',
      code,
      client_id: CLIENT_ID,
      client_secret: CLIENT_SECRET,
      redirect_uri: REDIRECT_URI,
    }),
  });
  if (!tokenResp.ok) return res.status(502).send('换取令牌失败');
  const { access_token } = await tokenResp.json();

  const infoResp = await fetch(`${IDP}/oauth/userinfo`, {
    headers: { Authorization: `Bearer ${access_token}` },
  });
  if (!infoResp.ok) return res.status(502).send('获取用户信息失败');
  const user = await infoResp.json();                 // {id, username, email, real_name}

  req.session.user = { accountId: user.id, name: user.real_name || user.username };
  res.redirect('/');
});

app.listen(3000);
```

对照实现（Java / Halo 插件，含「已绑定账户在回调处即拦截」「动态回调」「票据 Cookie」等完整处理）：
<https://github.com/NanmoWeb/halo-plugin-oauth-register>
