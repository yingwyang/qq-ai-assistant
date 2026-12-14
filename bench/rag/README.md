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
