# 备份安全与灾备升级计划

## 目标

在不删除现有未加密备份的前提下，把 MySQL、Qdrant、Redis、媒体和运行时配置备份升级为：

- 静态加密与明确的密钥来源。
- 每次备份都有完整性清单和 SHA-256。
- 至少一个可配置的第二副本目标。
- 自动化恢复演练和失败告警。

当前只有 C:、D: 两个本地卷。复制到另一本地卷只能算“同机第二副本”，不能宣称已满足异地灾备。

## 阶段

| 阶段 | 范围 | 验收 |
| --- | --- | --- |
| P0 盘点 | 清点现有备份、哈希、计划任务和恢复证据 | 只读盘点器可重复运行；最新 MySQL 恢复演练成功；Qdrant/Redis 完整性通过 |
| P1 加密与密钥 | 选定加密格式、密钥来源、轮换与离线恢复流程 | 加密备份可恢复；密钥不进入备份目录；旧明文备份不删除 |
| P2 全量接入 | MySQL、Qdrant、Redis、媒体/配置统一接入加密与 manifest | 四类资产均可校验并通过恢复/解包验证 |
| P3 第二副本 | 可配置复制目标、保留策略、同机/异地标记 | 复制后哈希一致；报告明确是否真正异地 |
| P4 运维收口 | 计划任务、恢复演练、告警、文档 | 定时任务成功；失败可告警；操作手册完整 |

## 安全边界

- 不把明文数据库口令、JWT、Qdrant API Key 或备份解密密钥写入仓库、日志或备份目录。
- 不删除现有明文备份，完成迁移并经过保留期后才讨论清理。
- 媒体备份接近 19 GB，加密方案必须支持流式处理，不能一次性读入内存。
- 恢复演练只能写临时数据库、临时 Collection 或临时目录。

## 当前 P0 发现

详细机器报告由 `backend/scripts/backup-inventory.ps1` 生成到 `backups/logs/backup-inventory-latest.json`。

## P0 验收记录（2026-12-21）

- 只读盘点器实跑退出码 0，`healthy=true`，无 issues。
- MySQL：最新备份 `1350.2 MB`，SHA-256 sidecar 与实际文件一致；历史备份保留，未删除。
- MySQL 恢复演练重新执行：恢复到临时库后 `37` 张表行数全部一致，耗时 `117 s`，临时库已自动删除。
- Qdrant：最新快照约 `667.1 MB`，manifest 中的 SHA-256 与实际文件一致，点数与导出时 Collection 一致。
- Redis：最新 RDB 非空且文件头为 `REDIS`，保留 SHA-256。
- 媒体镜像：`24030` 个文件、约 `18.65 GiB`；运行时配置镜像 `7` 个文件。
- 四个计划任务最近结果均为 `0`。
- 当前明确仍未加密、无第二副本，这两项分别进入 P1、P3，不在 P0 中改变现有备份。

## P1 加密与密钥

### 格式

- 加密格式：`QQBAK001`，AES-256-CBC + PKCS7，追加 HMAC-SHA256。
- HMAC 覆盖文件头、随机 IV 和全部密文；解密前先验证 MAC，失败不产生最终输出文件。
- 文件处理为流式，内存占用约 1 MiB，不把大文件整体读入内存。

### 密钥

- 生产密钥：`D:\ai\Documents\qq-web\backup-secrets\qqai-backup.key`
- 密钥为 32 字节随机值，Base64 存储；目录和文件 ACL 仅允许当前用户、SYSTEM、Administrators。
- 指纹：`B13E8F8E8D9B07084B1385D8BB77D3B58F104BCD33D06CF2F5E6A6A489EF56F2`
- 密钥不写入仓库、日志或备份目录。必须另存一份离线副本；丢失密钥等同于永久丢失加密备份。

### 工具

```powershell
# 查看指纹，不输出密钥内容
pwsh backend/scripts/backup-key.ps1 -Action Fingerprint

# 加密 / 检查 / 解密
pwsh backend/scripts/backup-crypto.ps1 -Action Encrypt -InputFile X.sql
pwsh backend/scripts/backup-crypto.ps1 -Action Inspect -InputFile X.sql.qqbak
pwsh backend/scripts/backup-crypto.ps1 -Action Decrypt -InputFile X.sql.qqbak -OutputFile X.restored.sql

# 自测：往返哈希、MAC 校验、篡改拒绝
pwsh backend/scripts/test-backup-crypto.ps1
```

### P1 验收记录（2026-12-21）

- 2 MiB 随机数据加密后成功解密，明文 SHA-256 一致。
- 对密文单字节篡改后，HMAC 校验拒绝。
- 使用生产密钥完成小文件加密、Inspect、解密往返，结果一致。
- 生产密钥 ACL 已收紧，密钥位于备份目录之外。
- 现有明文备份未删除、未覆盖；自动接入 MySQL/Qdrant/Redis/媒体备份留到 P2。

## P2 全量接入

### 已接入

- `db-backup.ps1`：每次 dump 后生成同名 `.qqbak` 和 `.qqbak.sha256`；`-Verify` 会额外解密加密副本并核对明文 SHA-256。
- `backup-snapshot.ps1`：Qdrant 快照导出后生成 `.qqbak`，manifest 记录密文大小、SHA-256、密钥指纹与 HMAC 校验结果。
- `backup-redis.ps1`：RDB 后生成 `.qqbak` 与 SHA-256 sidecar。
- `backup-media-archive.ps1`：把媒体与运行时配置镜像打成 tar 后流式文件加密，生成 manifest；日常快速恢复仍可用未加密镜像。
- `backup-inventory.ps1`：报告四类资产的加密状态；`-DeepEncryptedHash` 会深校验媒体归档 HMAC 和 SHA-256。

所有脚本默认保留原明文备份。需要临时关闭加密时可显式传入 `-Encrypt:$false`。

### P2 验收记录（2026-12-21）

- MySQL：新备份约 `1350.2 MB`，恢复 `37` 张表行数一致，加密副本 HMAC 通过，解密后与明文 SHA-256 一致。
- Qdrant：新快照 `199516` 点，明文 SHA-256 与 manifest 一致；加密快照约 `713.4 MB`，HMAC 与 sidecar 哈希通过。
- Redis：新 RDB 魔数为 `REDIS`，加密副本 HMAC 与 sidecar 哈希通过。
- 媒体/配置：镜像 `21348` 个文件、约 `18.10 GB`；首份加密 tar 归档 `16.87 GB`，manifest、SHA-256、HMAC 全部通过。
- 深盘点退出码 `0`，四类 `encryptedHmacValid=true`，`encryption.enabled=true`，issues 为 `0`。

### 保留策略事故与修正

执行首份 MySQL 加密备份时，原有“按份数保留”逻辑在磁盘上发现超过 14 份历史 dump，删除了一份迁移前的 `qq_chat-20261215-104023.sql`。这违反了 P2 的“不删除现有未加密备份”边界；该文件目前只找到残留的 `.sha256`，未找到第二副本。

修正后，MySQL、Qdrant、Redis 的自动保留只会清理已经存在 `.qqbak` 加密副本的备份。迁移前没有加密副本的明文备份一律跳过自动清理，等待 P3 完成第二副本和单独保留决策后再处理。

## P3 第二副本

`backend/scripts/backup-replica.ps1` 会把四类最新加密资产复制到可配置目标：

- MySQL `.sql.qqbak`
- Qdrant `.snapshot.qqbak`
- Redis `.rdb.qqbak`
- 媒体/配置 `.tar.qqbak`

复制后逐个文件核对 SHA-256，复制密钥文件的操作被明确禁止。目标为本地第二卷时报告 `locationType=same-host-second-volume`、`offsiteVerified=false`，不会把同机副本冒充异地灾备。传入 UNC 或远端路径时才标记为 remote，但仍需人工确认真实异地属性。

### P3 验收记录（2026-12-21）

- 默认目标：`C:\QQAI-Backup-Replica`。
- 首份复制 4 类资产全部成功，四类 SHA-256 均与源端一致。
- `keyCopied=false`。
- 报告明确为 `same-host-second-volume`、`offsiteVerified=false`。
- 盘点器已纳入第二副本状态，当前 `SecondCopy=true`、`Assets=4`、`Hashes=true`，同时保留“尚未满足真正异地灾备”的 warning。
- 真正异地目标仍需用户提供第二台机器、外接盘或对象存储；代码已支持可配置路径，但不能伪造异地验收。

## P4 运维收口

### 自动演练

`backend/scripts/run-disaster-recovery-drill.ps1` 默认验证全部四类资产：

- MySQL：生成新备份，恢复到临时库，逐表核对行数，并验证加密副本解密往返。
- Qdrant：解密最新快照，通过 HTTP 上传到临时 Collection，点数与 manifest 一致后删除。
- Redis：解密最新 RDB，用随机本地端口启动隔离实例，核对 `PING` 和 `DBSIZE` 后关闭。
- 媒体/配置：解密最新 tar，执行完整 `tar -tf`，核对文件数与顶层目录；旧 manifest 没有 tar 明文大小时会明确记录兼容模式。

报告写入 `backups/logs/disaster-recovery-drill-latest.json` 和同名时间戳 JSON。盘点器要求最近 45 天内有一份成功、覆盖四类资产且清理完成的报告。

### 计划任务

- 每日 05:15：`qqai-backup-ops`，复制加密资产并做浅盘点。已存在且大小/时间一致的文件使用元数据核对，避免每天重复读取约 18 GB 媒体文件。
- 每周日 06:00：`qqai-backup-deep-audit`，深校验媒体 HMAC/SHA-256，并对第二副本重新做内容哈希。
- 每月 1 日 08:00：`qqai-disaster-recovery-drill`，执行全资产恢复演练。
- 周日 04:30 MySQL 恢复演练、04:55 媒体归档任务继续保留。

`run-hidden.vbs` 已改为隐藏等待并透传子进程退出码。此前异步启动会让计划任务在脚本刚启动时误报 `0`；现在已用临时任务验证退出码 `7` 和 `0` 均原样进入 `LastTaskResult`。

### 失败告警

`run-backup-ops.ps1` 和全资产演练失败时会读取 `backend/.env` 的 `OPS_ALERT_WEBHOOK` 并 POST JSON。2026-12-21 使用本地 mock HTTP 接收端实测：演练失败退出码 `1`，接收端收到 `application/json`，报告记录 `alertDelivered=true`。

生产 `OPS_ALERT_WEBHOOK` 尚未配置，因此当前失败会在日志和计划任务结果中可见，但不会向外部推送。配置真实 webhook 后无需修改任务。

### P4 验收记录（2026-12-21）

- 月度计划任务已注册：`qqai-disaster-recovery-drill`，下次运行 `2027-01-01 08:00`。
- 定时入口实跑全资产演练成功，总耗时 `390.9 s`，`workCleanupOk=true`，四类资产全部通过。
- MySQL 新备份恢复到临时库，`37` 张表行数一致，加密副本往返成功，`131.5 s`。
- Qdrant 恢复 `199516` 点，`restoredPoints=199516`、`status=green`，`9.3 s`。
- Redis 临时实例 `DBSIZE=11`，与生产当前值一致，`1.4 s`。
- 媒体归档解密后 `tar -tf` 列出 `22125` 项、`21348` 个文件，与 manifest 一致，`248.7 s`。
- 每日 `qqai-backup-ops` 已实际触发，`LastTaskResult=0`；优化后再次运行第二副本元数据核对耗时约 `0.84 s`。
- 每周 `qqai-backup-deep-audit` 已实际触发，`LastTaskResult=0`；四类第二副本均以目标文件内容 SHA-256 对照 sidecar 校验通过，媒体归档 `encryptedHmacValid=true`。
- 盘点器退出码 `0`、`healthy=true`、issues 为空；深度审计后只剩“生产 webhook 未配置”和“第二副本不是真正异地”两条长期 warning。日常浅盘点会额外提示第二副本本次使用元数据核对。
