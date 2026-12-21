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

快照生成在命名卷中，需导出到 D 盘：

```powershell
docker cp qqai-qdrant:/qdrant/snapshots/qqai_messages_v1_512_cosine/. `
  D:\ai\Documents\qq-web\qdrant-runtime\snapshots-export\
```

大批量导入后若快照报 WAL 文件缺失，先重启 Qdrant 容器，再创建快照并做恢复演练。
