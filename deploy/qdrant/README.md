# Qdrant 单机部署

Qdrant 只作为可重建的向量索引，消息与切片事实源仍在 MySQL。Windows bind mount 会被 Qdrant 判定为不支持的文件系统，可能造成 WAL 快照和恢复损坏，因此在线数据使用 Docker 管理的 Linux 命名卷：

```text
qqai_qdrant_storage
qqai_qdrant_snapshots
```

仓库外目录只保存配置、迁移断点、导出的快照和其他备份：

```text
D:\ai\Documents\qq-web\qdrant-runtime\
├── snapshots-export\
├── import-checkpoint-*.json
└── qdrant.env
```

`qdrant.env` 至少包含：

```dotenv
QDRANT_API_KEY=<本地随机生成的强密钥>
```

启动：

```powershell
docker compose --env-file D:\ai\Documents\qq-web\qdrant-runtime\qdrant.env `
  -f .\deploy\qdrant\docker-compose.yml up -d
```

检查：

```powershell
Invoke-RestMethod http://127.0.0.1:6333/healthz
```

端口只绑定 `127.0.0.1`。镜像固定为 `v1.20.4`，升级前先创建 MySQL 和 Qdrant 快照，并验证恢复。

## 后端接入

在 `backend/.env` 中配置：

```dotenv
KB_QDRANT_ENABLED=true
KB_QDRANT_URL=http://127.0.0.1:6333
KB_QDRANT_COLLECTION=qqai_messages_current
KB_QDRANT_API_KEY=<与 qdrant.env 相同>
KB_QDRANT_MODEL_VERSION=BAAI/bge-small-zh-v1.5@354763b9b1357bc9
```

P4 后查询只使用 Qdrant；Qdrant 关闭、不可用或查询失败时降级为关键词召回，不再扫描 MySQL JSON 向量。

管理员可用 `GET /api/kb/vector-shadow` 查看 Qdrant 可用性、历史影子统计和运维对账状态。

## 导入现有 MySQL 向量

在仓库根目录执行：

```powershell
python -m venv D:\ai\Documents\qq-web\qdrant-runtime\.venv
D:\ai\Documents\qq-web\qdrant-runtime\.venv\Scripts\python.exe -m pip `
  install -r .\deploy\qdrant\requirements.txt

$env:TMP = 'D:\ai\Documents\qq-web\qdrant-runtime\tmp'
$env:TEMP = $env:TMP
D:\ai\Documents\qq-web\qdrant-runtime\.venv\Scripts\python.exe `
  .\deploy\qdrant\import_mysql_vectors.py `
  --model-version 'BAAI/bge-small-zh-v1.5@354763b9b1357bc9'
```

按当前全量数据只读对账。缺少集合、别名指向错误或总数不一致时返回失败，不创建资源或修复别名。省略 `--validate-current` 时按导入断点范围核对。

```powershell
D:\ai\Documents\qq-web\qdrant-runtime\.venv\Scripts\python.exe `
  .\deploy\qdrant\import_mysql_vectors.py `
  --model-version 'BAAI/bge-small-zh-v1.5@354763b9b1357bc9' --validate-only --validate-current
```

验收当前完整范围时追加 `--validate-current`，忽略历史导入 checkpoint 的 `max_id`。

脚本默认自动识别旧列：`message_embedding.vector` 存在时直接导入原向量；V10 删列后改为按 `chunk_text` 调用本地 Embedding sidecar 重建。也可显式指定来源：

```powershell
D:\ai\Documents\qq-web\qdrant-runtime\.venv\Scripts\python.exe `
  .\deploy\qdrant\import_mysql_vectors.py `
  --source reembed `
  --collection qqai_messages_v1_512_cosine_rebuild `
  --model-version 'BAAI/bge-small-zh-v1.5@354763b9b1357bc9'
```

重建应使用新的 Collection 名称；完整导入与群/账号对账通过后脚本才切换 Alias。脚本默认拒绝重建当前 Alias 指向的在线 Collection。`--limit` 只用于抽样验证，不会切换 Alias。

快照生成在命名卷中，需导出到 D 盘：

```powershell
docker cp qqai-qdrant:/qdrant/snapshots/qqai_messages_v1_512_cosine/. `
  D:\ai\Documents\qq-web\qdrant-runtime\snapshots-export\
```

大批量导入后若快照报 WAL 文件缺失，先重启 Qdrant 容器，再创建快照并做恢复演练。

定时备份可调用仓库内脚本；脚本会在 5xx 时重启一次 Qdrant 并重试，导出后校验 SHA-256，并默认保留最近 7 份：

```powershell
.\deploy\qdrant\backup-snapshot.ps1 -Keep 7
```

用 PowerShell 7.2+ 安装每日运维任务。仅更新现有三个任务的执行方式时加 `-UpdateActionsOnly`，保留原触发器。备份加密模块不支持 Windows PowerShell 5.1。

```powershell
.\deploy\qdrant\install-ops-tasks.ps1 -BackupAt 04:15 -StabilityAt 04:45
```

任务以当前登录用户运行，因此只在用户已登录且 Docker Desktop 可用时执行。稳定性证据写入 `qdrant-runtime\stability`。

只有备份脚本默认调用 `ensure-qdrant.ps1`。手动补备可传 `-NoRestart` 禁止拉起 Docker 或重启容器。日检和切换预检只读探测，故障时保留证据。

安装器还会注册只读任务 `QQAI-Qdrant-P4-Readiness`，从 `2027-01-04 17:10` 开始每日运行 P4 门禁；门禁通过前不会执行任何数据库变更。

P4 退役前只读检查：

```powershell
.\deploy\qdrant\p4-readiness.ps1 -RequiredDays 14
```

`QQAI-Qdrant-Stability` 每天运行同一脚本的 `-Daily` 模式。每日结果、严格门禁、现场备份、审批和回滚见 [P4 操作说明](../../doc/P4-CUTOVER-REMINDER.md)。

P4 切换前只读预检：

```powershell
.\deploy\qdrant\p4-cutover-preflight.ps1 `
  -RepoRoot D:\ai\Documents\qq-web\qq-ai-assistant-p4 `
  -EnvFile D:\ai\Documents\qq-web\qq-ai-assistant\backend\.env
```

生产切换、V10/Flyway 顺序、OPTIMIZE、验收和回滚步骤见 `P4-CUTOVER-RUNBOOK.md`。

切换后只读验收：

```powershell
.\deploy\qdrant\p4-post-cutover-verify.ps1 `
  -RepoRoot D:\ai\Documents\qq-web\qq-ai-assistant-p4 `
  -EnvFile D:\ai\Documents\qq-web\qq-ai-assistant\backend\.env
```

P4 表空间回收演练：

```powershell
.\deploy\qdrant\p4-dry-run.ps1
```

从主线执行，默认读取最新加密 MySQL 备份和同级 `qq-ai-assistant-p4` 的候选 jar。使用独立的本机 MySQL 进程和随机端口，验证 Flyway V10、表空间回收和第二次恢复。演练不会启动 Spring 应用或连接生产 MySQL。
