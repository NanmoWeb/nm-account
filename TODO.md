# TODO

- [x] 1. 分开打包 core 与 plugin（fat jar 不再内嵌插件；运行期由 `plugins/` 目录装载，PLUGIN_DIR 可覆盖）
- [x] 2. 所有子项目文件夹更名为 nm-account-xxx（artifactId 保持不变，部署脚本路径已同步）
- [x] 3. 增加账户改为一个弹窗，包含设置密码（支持随机生成密码）
- [x] 4. 删除废弃的个人数据邮箱栏；增加改密码功能（POST /api/me/password）
- [x] 5. 注册页支持退回主页（左上角悬浮链接 + 底部链接）
- [x] 6. 删除调用浏览器自带提示，改用类似 toast 的通知悬浮窗（app.js 全局 toast + 删除操作内联二次确认）
- [x] 7. Halo 注册门禁插件（`halo-plugin-oauth-register`）
  - [x] 注册页/注册 API 未验证时强制跳转 account 站 OAuth 验证
  - [x] 回调换 token、颁发票据 Cookie（30 分钟、HttpOnly），持票据放行
  - [x] 回调地址跟随访问域名（c7.nmkangaroo.top:2907 与 nmkangaroo.top 各自闭环）
  - [x] 后台对照表数据结构 `OAuthBinding` + Console 列表页
  - [x] 注册提交的 403（CSRF/登录态冲突）改写为带提示回注册页，不再抛裸 Access Denied
  - [x] 对照表写入端到端验证：注册成功即写入 `OAuthBinding`
        （实测 `haloUsername=bd01 ↔ oauthUsername=admin, oauthUserId=1`）
- [x] 8. 账号站友好错误页（`FriendlyErrorController`）：浏览器看同风格 HTML，`/api/**` 仍返回 JSON
- [x] 9. 授权确认页改为新版 Google 风格（双栏卡片 + 账号胶囊 + 权限列表 + 蓝色胶囊按钮）
- [x] 10. Halo 插件支持在服务器上用 javac 远程构建（Zulu 21 + Halo 自带依赖，见 DEPLOY 第十三章）
- [x] 11. 修复注册 403 / 字段为空 / 对照表未写入（不读请求体 + 以「出现新用户」判定成功）

## 后续可做

- [ ] 管理后台把「插件设置」也纳入 account 站统一管理（目前 Halo 侧走 Halo 控制台配置）
- [ ] 远程编译脚本化（`scripts/build-remote.sh`，固定 Azul Zulu 25 + Maven 3.9.16 路径）
- [ ] 授权页支持多语言（当前固定中文）
