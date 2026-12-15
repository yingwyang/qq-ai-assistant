# 邮箱验证码找回密码（SMTP 重置）

## 功能

- 登录页「忘记密码？」→ `/reset-password` 两步表单：邮箱 → 6 位验证码 + 新密码。
- 后端接口（公开、无需登录）：
  - `POST /api/auth/password-reset/request` `{ "email": "..." }`：发送 6 位验证码（10 分钟有效）。
  - `POST /api/auth/password-reset/confirm` `{ "email": "...", "code": "123456", "newPassword": "..." }`：校验并重置密码。
- 重置成功后 `tokenVersion + 1`，该账号所有已签发 JWT 立即失效；验证码一次性使用，最多尝试 5 次。
- 防账号枚举：无论邮箱是否绑定账号，请求接口均返回 200 `ApiResponse.success()`（仅参数校验/限流报错）。
- 同一邮箱对应多个账号时不发送/不重置，需管理员处理；新密码规则与改密码一致：8-64 位，同时含大小写字母与数字，允许 `@$!%*?&`。
- 请求限流：IP 10 次/10 分钟 + 邮箱 5 次/10 分钟；确认限流：IP 20 次/10 分钟 + 邮箱 10 次/10 分钟；验证码连续错误 5 次后作废。
- 验证码只存 BCrypt 哈希（表 `password_reset_codes`，Flyway `V4__password_reset_codes.sql`）；日志不打印验证码。

## SMTP 配置（`backend/.env`，已被 .gitignore 忽略）

QQ 邮箱：网页版「设置 → 账户 → POP3/IMAP/SMTP 服务」开启 SMTP，生成**授权码**（不是登录密码）。

```dotenv
MAIL_ENABLED=true
MAIL_HOST=smtp.qq.com
MAIL_PORT=465
MAIL_SSL_ENABLED=true
MAIL_USERNAME=your-account@qq.com
MAIL_PASSWORD=你的SMTP授权码
MAIL_FROM=your-account@qq.com
MAIL_FRONTEND_URL=http://localhost:5173
```

- 163 邮箱：`smtp.163.com:465`；Gmail：`smtp.gmail.com:587` + `MAIL_SSL_ENABLED=false`、`MAIL_STARTTLS_ENABLED=true` + 应用专用密码。
- 未配置/未启用时请求接口仍返回通用成功，但不会发信（后端日志 WARN）；用户需由管理员在后台重置密码。
- 不要把授权码写进仓库、文档或聊天；泄露后到邮箱设置里「关闭服务」再重新开启生成新授权码。
- 配置在 `backend/.env`，启动时由 `spring-dotenv` 加载；修改后重启后端。

## 使用前提

- 账号已在「个人中心 → 资料修改」绑定邮箱，且该邮箱只对应一个有效账号（当前数据库按 `users.email` 忽略大小写匹配）。
- 注册流程仍不要求邮箱；用户可登录后在个人中心补填。

## 验证

- 单测：`PasswordResetServiceTest` 8 个（发送哈希/TTL、未知/重复/禁用邮箱不发信、发信失败清理、正确验证码重置 + tokenVersion+1、错误计数、5 次作废、过期清理、未知邮箱/无验证码）。
- 2026-12-16 真实 SMTP 实测：
  - 向管理员绑定邮箱请求验证码（200，库中验证码为 BCrypt 哈希、TTL≈600s，邮件成功到达）；
  - 临时测试账号插入已知验证码后 `confirm` 200，新密码登录 200、旧密码登录 401，`token_version` 0→1，验证码行被删除；
  - Playwright 实测 `/login → 忘记密码？ → /reset-password` 9/9：发送验证码 200、显示通用提示、第二步表单、确认 200、显示密码已重置、清空本地登录态、无页面错误；测试用户与验证码已清理。
