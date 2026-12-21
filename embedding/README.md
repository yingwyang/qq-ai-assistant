# embedding

本目录是 QQAi 的本地向量化 sidecar：加载本地 `BAAI/bge-small-zh-v1.5`（512 维），
对 Spring 后端暴露 OpenAI 兼容的 `POST /v1/embeddings`。

目录约定：

```
embedding/
├── server.py              # FastAPI sidecar（127.0.0.1:8099）
├── requirements.txt
├── download-model.ps1     # 下载模型到 models/bge-small-zh-v1.5
├── models/                # 模型文件不入库，只保留 .gitkeep
└── README.md
```

## 1. 下载模型

```powershell
powershell -ExecutionPolicy Bypass -File embedding/download-model.ps1
# 或走 HuggingFace 镜像
powershell -ExecutionPolicy Bypass -File embedding/download-model.ps1 -Backend hf
```

默认落到 `embedding/models/bge-small-zh-v1.5`（约 95MB）。模型文件被 `embedding/.gitignore` 忽略，
只提交脚本与目录占位。

## 2. 安装依赖并启动

```powershell
cd embedding
python -m venv .venv
.\.venv\Scripts\pip install -r requirements.txt
.\.venv\Scripts\python server.py
# 监听 127.0.0.1:8099
```

环境变量：`KB_MODEL_PATH`（默认 `./models/bge-small-zh-v1.5`）、`KB_DEVICE`（默认 `cpu`）、`KB_PORT`（默认 `8099`）。

## 3. 验证

```powershell
curl.exe http://127.0.0.1:8099/health
curl.exe -X POST http://127.0.0.1:8099/v1/embeddings `
  -H "Content-Type: application/json" `
  -d '{\"input\":[\"部署方案定了吗\",\"服务器部署方案\"]}'
```

返回 `data[].embedding` 为 512 维浮点数组。

## 4. 后端配置

```yaml
kb:
  embedding:
    base-url: http://127.0.0.1:8099/v1
    model: BAAI/bge-small-zh-v1.5
    dim: 512
    local-path: D:/ai/Documents/qq-web/qq-ai-assistant/embedding/models/bge-small-zh-v1.5
```

仅监听回环地址；不要把 8099 暴露到公网。

## 5. 由组件控制托管（推荐）

后端 `application.yml` 的 `component.components` 已注册 `id: embedding` 的 sidecar 组件，
管理员可在 **管理后台 → 组件控制**（`/admin?tab=components`）启动、停止、重启；
其 `auto-start` 默认开启，登录/自动启动时会检查并拉起未运行的 sidecar。

- 运行入口：`${EMBEDDING_PYTHON:python} server.py`，工作目录 `${EMBEDDING_HOME:../embedding}`；
  需要覆盖解释器或目录时设置 `EMBEDDING_PYTHON` / `EMBEDDING_HOME`。
- 后端启动完成后会自动拉起并预热 sidecar，不依赖管理员登录；由 `EMBEDDING_START_ON_BOOT=true` 和 `KB_EMBEDDING_WARMUP_ON_START=true` 控制，预热最长等待 `KB_EMBEDDING_WARMUP_TIMEOUT_MS=180000`。
- 只允许手动启停：设置 `EMBEDDING_AUTO_START=false`（登录与开机自动启动都会跳过，但组件页仍可手动启动）。
- 探活：`GET http://127.0.0.1:8099/health`（HTTP 2xx），启动超时 120 秒，日志在
  `backend/logs/components/embedding.log`。
- `/health` 在模型首次加载前会返回 `not_loaded`；组件显示“运行中”表示 Python 进程与 HTTP 端口已就绪，
  首次向量请求才会加载模型。sidecar 不可用时知识库自动降级为关键词检索，不阻塞主链路。
- 自动拉起/进程托管已由组件控制负责；watchdog 默认只报告 8099 状态，不再自动拉起
  （需要旧行为可在手工运行时加 `-HealEmbedding`）。
