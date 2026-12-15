# 邀请码注册（2026-12-15）

可选门禁：开启后 `/api/auth/register` 必须携带一个有效邀请码；默认关闭，行为与原来一致。

## 开关

`backend/src/main/resources/application.yml`：

```yaml
app:
  registration:
    enabled: ${APP_REGISTRATION_ENABLED:true}
    require-invite: ${REGISTRATION_REQUIRE_INVITE:false}
```

`.env` 设置 `REGISTRATION_REQUIRE_INVITE=true` 后重启后端生效。前端注册表单已包含可选「邀请码」输入框（留空不提交该字段）；开启门禁后用户需填写管理员生成的邀请码。管理员可在后台 `/admin?tab=invite-codes`（「邀请码管理」）生成与停用。

## 注册请求

```json
POST /api/auth/register
{ "username": "alice", "password": "Passw0rd!", "nickname": "A", "inviteCode": "ABCD2345" }
```

- `inviteCode` 可选；开关关闭时忽略。
- 校验顺序：先查用户名是否重复（重复不消耗邀请码），再原子消费邀请码，最后创建用户。
- 失败返回 400：`需要邀请码才能注册` / `邀请码无效` / `邀请码无效、已过期或已用尽`。
- 邀请码大小写不敏感（统一转大写）。

## 管理员 API（需 ADMIN 登录 Cookie `qqai_token`）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/admin/invite-codes` | 创建：`{"maxUses":2,"expiresAt":"2026-12-20T00:00:00","note":"..."}`；`maxUses` 1–1000 默认 1，`expiresAt` 省略为永不过期 |
| GET | `/api/admin/invite-codes` | 最近 100 条，按创建时间倒序 |
| POST | `/api/admin/invite-codes/{id}/revoke` | 停用（不删除记录，保留已用次数） |

邀请码为 8 位，字符集去掉 0/O/1/I 等易混淆字符。

## 数据与并发

- 迁移：`backend/src/main/resources/db/migration/V3__add_invite_codes.sql`（`invite_codes` 表，`code` 唯一索引）。
- 消费是一条原子更新：`used_count = used_count + 1 WHERE active AND used_count < max_uses AND (expires_at IS NULL OR expires_at > now)`，返回 0 行即拒绝，不会超发。

## 验证记录（2026-12-15）

- 生产库已执行 V3：`flyway_schema_history` 版本 1/2/3 均为 success=1；`invite_codes` 9 列符合实体。
- 集成测试 `InviteCodeServiceIntegrationTest` 6 个用例：创建与消费、用尽、无效/空码、过期、停用、并发（10 线程抢 `maxUses=3`，恰好成功 3、`used_count=3`）、列表顺序与参数校验。
- MySQL 实测（临时以 `REGISTRATION_REQUIRE_INVITE=true` 启动）：管理员 API 创建/列表/停用正常；无码注册 400、有码注册 200、用尽复用 400；测试用户与邀请码已从库中清理，后端已按默认（false）重启。
- 前端（2026-12-15）：`UserLogin.vue` 注册表单新增邀请码输入框，`authApi.register` 第 4 参数 `inviteCode` 仅在非空时提交，成功后清空；`npm run guard`、`npm run build` 均通过。未做浏览器端真机点击验证（需后端开启门禁并登录界面）。

补充（2026-12-15 晚）：`/login` 主登录页 `LoginPage.vue` 的注册表单此前漏加邀请码输入（只有 `UserLogin.vue` 有），门禁开启后经该页面注册会被 400 拒绝。现已补齐：可选邀请码输入（自动转大写、最多 32 字符）、草稿持久化、注册成功后清空，并作为第 4 参数传给 `authApi.register`（空值不提交字段）。`npm run guard`、`npm run build` 通过。

## 管理后台页面（2026-12-15）

- 入口：`/admin?tab=invite-codes`，侧栏系统分组「邀请码管理」（`AdminInviteCodes.vue`，懒加载）。
- 功能：生成邀请码（可用次数 1–1000、可选过期时间、可选备注）；生成后高亮展示并可复制；列表展示编号/邀请码/已用上限/过期时间/状态/备注/创建人/创建时间（最近 100 条）；有效码可停用（`ConfirmDialog` 二次确认，禁用原生 confirm）。
- 状态判定：`已停用`（active=false）优先于 `已过期`（expiresAt ≤ now）、`已用尽`（usedCount ≥ maxUses）、`有效`；只有“有效”显示停用按钮。
- 验证：`npm run guard`、`npm run build` 通过；`check-admin-shell.mjs` **18/18**（新增页已纳入，15 个页面可开且有统一页头；顺手把脚本里的轮询断言路径从废弃的 `/api/system/component-status` 更正为当前使用的 `/api/system/components`）；Playwright 实测 **10/10**（生成 NPDD4G9R、列表显示 0/3 且有效、ConfirmDialog 标题「停用邀请码」、确认后状态变已停用且按钮消失、无页面错误）；测试邀请码已从 `invite_codes` 删除。
