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

只做对账不写入：

```powershell
D:\ai\Documents\qq-web\qdrant-runtime\.venv\Scripts\python.exe `
  .\deploy\qdrant\import_mysql_vectors.py `
  --model-version 'BAAI/bge-small-zh-v1.5@354763b9b1357bc9' --validate-only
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

安装每日运维任务：

```powershell
.\deploy\qdrant\install-ops-tasks.ps1 -BackupAt 04:15 -StabilityAt 04:45
```

任务以当前登录用户运行，因此只在用户已登录且 Docker Desktop 可用时执行。稳定性证据写入 `qdrant-runtime\stability`。

计划任务执行前会调用 `ensure-qdrant.ps1`：若 daemon 未运行，会通过 `docker desktop start --timeout 180` 启动 Docker Desktop，再等待 Qdrant 恢复。任务仍要求当前用户已登录。

安装器还会注册只读任务 `QQAI-Qdrant-P4-Readiness`，从 `2027-01-04 17:10` 开始每日运行 P4 门禁；门禁通过前不会执行任何数据库变更。

P4 退役前只读检查：

```powershell
.\deploy\qdrant\p4-readiness.ps1 -RequiredDays 14
```

该脚本只检查稳定期、漂移、失败任务、孤儿向量和快照新鲜度，不会删除或修改 MySQL 向量列。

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

脚本会把指定 MySQL 备份恢复到独立的 `qq_chat_p4_dry_run_*` 临时库，直接执行仓库中的 `V10__retire_message_embedding_vector.sql` 和 `OPTIMIZE TABLE`，核对行数与切片文本，并自动删除临时库。生产库不会被修改。
