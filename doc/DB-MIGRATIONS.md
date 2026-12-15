# 数据库结构迁移（Flyway）

> 2026-12-15 起，库结构由 Flyway 管理，Hibernate 不再自动改表（`spring.jpa.hibernate.ddl-auto=none`）。
> 基线脚本：`backend/src/main/resources/db/migration/V1__baseline.sql`（31 张表，415 列，从生产库导出）。

## 1. 现状与配置

| 配置 | 值 | 说明 |
|---|---|---|
| `spring.flyway.enabled` | `true`（`.env` 的 `FLYWAY_ENABLED`） | 启动即校验/应用迁移 |
| `spring.flyway.locations` | `classpath:db/migration` | 迁移脚本目录 |
| `spring.flyway.baseline-on-migrate` | `true` | 已有库自动基线化 |
| `spring.flyway.baseline-version` | `1` | 基线记为版本 1 |
| `spring.jpa.hibernate.ddl-auto` | `none`（`.env` 的 `JPA_DDL_AUTO`） | 禁止 Hibernate 改表 |

测试环境（`backend/src/test/resources/application.yml`）保持 `flyway.enabled=false` + `ddl-auto=create`，用 H2 内存库，不受影响。

## 2. 三种启动场景

| 场景 | Flyway 行为 | 验证结果（2026-12-15） |
|---|---|---|
| 全新空库 | 执行 `V1__baseline.sql` 建 31 张表，再写 `flyway_schema_history` | 临时库 `qq_chat_flyway_test`：31 张业务表 + 历史表，健康检查 200 |
| 已有结构、无历史表（升级现有部署） | 按 `baseline-version=1` 记一条 `BASELINE`，不重复执行 V1 | 临时库 `qq_chat_flyway_existing`：`type=BASELINE, version=1`，业务表未被改动 |
| 生产库 `qq_chat` | 同上，基线化后正常启动 | `type=BASELINE, version=1, success=1`；健康检查 200；消息 111,748 / 向量 90,183 行数与迁移前一致 |

结构一致性：生产库与基线脚本逐列对比 **415 列全部一致**（无单边列）。

## 3. 新增迁移的规范

1. 文件命名：`V2__short_description.sql`、`V3__...`，版本号递增，描述用下划线。
2. 已应用过的脚本**不可修改**（Flyway 校验 checksum）；改错就新增一条反向迁移。
3. 一条迁移只做一件事；大表 `ALTER` 放低峰期，必要时用 `pt-online-schema-change`/`gh-ost` 在库外执行后，把结果写成幂等迁移（`IF NOT EXISTS`）并 `flyway repair` 对齐。
4. 迁移里不要写 `USE`、`CREATE DATABASE`；只操作当前连接的库。
5. 加列优先 `NULL` 或带默认值，避免长事务锁表；MySQL 8 的 instant add column 对末尾加列有效。
6. 每次迁移前先备份（`pwsh backend/scripts/db-backup.ps1`）。

示例 `V2__add_message_source.sql`：

```sql
ALTER TABLE messages ADD COLUMN source VARCHAR(20) NULL COMMENT '消息来源渠道' AFTER group_id;
```

## 4. 本地验证迁移的标准动作

```powershell
# 1) 备份
pwsh backend/scripts/db-backup.ps1

# 2) 用临时库验证「全新库」路径
mysql -h 127.0.0.1 -u root -e "DROP DATABASE IF EXISTS qq_chat_mig_test; CREATE DATABASE qq_chat_mig_test CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci"
$env:DB_URL='jdbc:mysql://localhost:3306/qq_chat_mig_test?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false'
$env:SERVER_PORT='8082'
java -jar backend/target/qq-ai-assistant-1.0-SNAPSHOT.jar
# 访问 /api/system/health，确认 200，再查 flyway_schema_history

# 3) 清理
mysql -h 127.0.0.1 -u root -e "DROP DATABASE qq_chat_mig_test"
```

## 5. 回滚

Flyway 社区版没有 `undo`。回滚策略：

1. 代码回滚到旧版本（旧版本仍可读新库，只要迁移是向后兼容的加列）。
2. 需要撤销结构时，写一条新的 `V<n>__revert_xxx.sql` 正向迁移。
3. 迁移造成数据损坏时，用 `doc/BACKUP-RESTORE.md` 的备份恢复，再 `flyway repair` 对齐历史表。

## 6. 与 `init-mysql.sql` 的关系

`backend/src/main/resources/init-mysql.sql` 是 2026-08 的全新部署脚本（建库 + 建表 + 初始数据），保留作为手工部署参考；**日常部署与升级以 Flyway 为准**。两者结构如需同步，以 `V1__baseline.sql` 为唯一事实来源。

## 7. 已知警告

- Flyway 9.22.3（Spring Boot 3.2 默认）对 MySQL 9.5 会打印「support has not been tested」警告。本次已验证 baseline / migrate / validate 三条路径在 MySQL 9.5 上均正常；若要消除警告需升级到 Flyway 10 并额外引入 `flyway-mysql` 模块，属于独立技术债。
- 初始数据（积分规则、默认管理员）仍由 `DataInitializer` / `CreditRuleService` 在启动时补齐，不在迁移脚本内；多实例同时启动时需确认这些初始化逻辑幂等。

## 8. 待补

- 把 `init-mysql.sql` 的初始数据（积分规则等）收敛成 `V2__seed_data.sql`，或明确由 `DataInitializer` 负责
- 大表在线变更工具（gh-ost/pt-osc）接入流程
- 迁移失败告警（启动失败应触发通知，而不是等人发现服务没起来）
