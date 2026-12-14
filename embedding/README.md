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
