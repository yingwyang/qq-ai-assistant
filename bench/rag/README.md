# RAG 评测集

`questions.example.jsonl` 是格式模板（`group_id` 与 `gold_message_ids` 需替换成真实值）。
复制成 `questions.jsonl` 后逐条标注。

字段：

| 字段 | 说明 |
|---|---|
| `id` | 题号 |
| `group_id` | 群号（检索强制按群隔离） |
| `question` | 真实问法（口语化，可含指代） |
| `gold_message_ids` | 能回答该问题的原消息 `messages.id`（至少 1 条） |
| `type` | decision / fact / multi-hop / file / timeline |

标注建议：先标 30 条冒烟（每类 5–6 条），跑出 Recall@5 后再扩到 100–120 条。

运行：

```powershell
$env:QQAI_TOKEN = "<ADMIN_JWT>"
python bench/rag/eval.py --file bench/rag/questions.jsonl --out bench/rag/results/baseline.csv
```

输出：控制台 Recall@5 / 按类型召回；`results/baseline.csv` 逐题结果 + `results/summary.json`。

## 校验、延迟与图表

```powershell
python bench/rag/validate.py                      # 题量/id/gold 存在性与已索引校验
python bench/rag/bench_latency.py --runs 3        # 检索 P50/P95
python bench/rag/make_charts.py                   # 生成 doc/assets/rag/fig5-*.png
```

最终 100 题结果与章节稿见 `doc/RAG-第5章.md`（素材稿：`doc/RAG-第5章实验素材.md`）。

## 全库历史消息回填

```powershell
# 群列表（每行一个群号），可由 SQL 生成：
# SELECT m.group_id FROM messages m WHERE ... AND NOT EXISTS (SELECT 1 FROM message_embedding e WHERE e.message_id=m.id) GROUP BY m.group_id;
python bench/rag/backfill_kb.py --token-file <ADMIN_JWT文件> --groups-file groups.txt --batch 1000
python bench/rag/backfill_kb.py --token-file <ADMIN_JWT文件> --groups-file groups.txt --dry-run
```

脚本按群循环：读取 `/api/kb/status` 的 pending → `POST /api/kb/reindex` 投递一批 → 等 pending 下降并连续 `--stable-seconds` 不再变化后再投下一批，避免同一批未索引消息被重复入队。失败群会单独报告并以非零退出码结束；一批无新增索引时（剩余为清理后不足 2 字/纯 CQ 等被切片器跳过的消息）会打印 notice 并跳过该群。

## 答案质量三组对照

```powershell
# 默认读取 100 题（questions.jsonl）；需后端 8081、embedding sidecar 8099、AstrBot 6185 在线
$env:QQAI_TOKEN = "<ADMIN_JWT>"
python bench/rag/eval_answer.py --limit 100 --workers 6 --out bench/rag/results/answer-eval-100-v2.csv
```

- `none`：无检索直接问模型
- `full`：与 gold 同一天的群消息全量拼接（12000 字上限）
- `rag`：`/api/kb/search` Top-5 证据块
- 由 AstrBot 模型作答、同模型做 1–5 分裁判；需要 `backend/.env` 的 `ASTRBOT_TOKEN` 与 MySQL 客户端
