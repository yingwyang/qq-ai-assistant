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

实时检索、延迟测量、邻域评测、制作快照和直接作答都需要指定接收账号。同一份评测使用同一账号，官方群填 `official`。基于已冻结快照的离线统计无需登录。仅在允许向模型提供原文时运行作答和评分，检索测试无需外部生成模型。

```powershell
$env:QQAI_TOKEN = "<有权查看目标群的登录令牌>"
$env:QQAI_SELF_QQ = "<接收账号>"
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
# 先生成与 KbChunker 对齐的群列表和只读盘点
pwsh backend/scripts/rag-pending-inventory.ps1 -GroupsFile bench/rag/runs/pending-groups.txt

$env:QQAI_TOKEN = '<ADMIN_JWT>'
python bench/rag/backfill_kb.py --groups-file bench/rag/runs/pending-groups.txt --dry-run
python bench/rag/backfill_kb.py --groups-file bench/rag/runs/pending-groups.txt --batch 500
```

脚本按群循环：读取 `/api/kb/status` 的 pending → `POST /api/kb/reindex` 投递一批 → 等 pending 下降并连续 `--stable-seconds` 不再变化后再投下一批。支持环境变量鉴权、HTTP 重试、原子 checkpoint、断点续跑、dry-run、运行报告和 `--no-progress-timeout` residual 判定。完整操作说明见 [RAG-BACKLOG-OPERATIONS.md](../../doc/RAG-BACKLOG-OPERATIONS.md)。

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

### 独立裁判、重复采样与统计区间

`eval_answer.py` 保留 `none` / `full` / `rag` 三组，默认仍为原来的
`opencodego/deepseek-v4.1-flash` 单次作答与同源裁判。可在下一次实跑时显式配置
不同裁判模型和独立重复，CSV 会带 `run`、`answer_model`、`judge_model`：

```powershell
python bench/rag/eval_answer.py --limit 100 --workers 6 --repeats 3 --answer-model opencodego/deepseek-v4.1-flash --judge-model other-provider/independent-judge --out bench/rag/results/answer-eval-independent.csv
```

模型引用格式为 `provider/model`（仅按第一个 `/` 拆分，后续斜线属于模型名）。
`score=0` 或异常行不会在统计时被静默剔除；失败单列计数并按 0 分保守计入。

```powershell
# 现有 2026-12-15 单次数据的统计复核，不调用模型；固定 seed 可复现
python bench/rag/eval_stats.py --file bench/rag/results/answer-eval-100-v2.csv --out-json bench/rag/results/answer-eval-100-v2.stats.json --out-md bench/rag/results/answer-eval-100-v2.stats.md

# 结构/统计纯单测（12 项，标准库）
python -m unittest discover -s bench/rag -p "test_eval_*.py" -v
```

`eval_stats.py` 输出各方案平均分/良好率的 95% bootstrap CI，以及相对于 `rag`
的同题配对差 CI 与配对符号翻转随机化 p 值；带 `run` 时先在题内汇总，再按题重采样。
区间只反映这 100 题的抽样稳定性，不消除同源裁判偏差。独立模型实跑是后续工作，
现有论文表仍是单次同源结果。

### 邻域证据覆盖（只读，不生成）

`eval_neighbors.py` 调真实 `/api/kb/search?...&neighbors=true`，Top-K 行数和锚点
排名不变，邻域嵌在每个锚点的 `neighbors` 中。生成链路把全部锚点优先编号 `1..K`，
再追加去重邻域；`KbContextBuilder` 与响应的 `citations` 共用同一扁平序列。

```powershell
python bench/rag/eval_neighbors.py --token <ADMIN_JWT> --out-json bench/rag/results/neighbor-coverage-100.json --out-csv bench/rag/results/neighbor-coverage-100.csv
```

报告 `anchorRecall`（原 Top-K 锚点命中）与 `evidenceRecall`（加去重邻域后的证据
包含），差值只代表邻域作为背景带入的 gold，不是排序 Recall 提升。2026-12-17 在
已增长到 46,710 条有效群消息、38,835 行向量的真实快照上复测：100 题锚点命中
93，邻域命中同为 93（0 题仅靠邻域救回），平均每题 24.83 条证据（新增邻域 19.83），
证据正文均值 608.4 字、最大 1330 字。结论是补充对话语境，未观察到检索覆盖增益。

### 冻结快照、独立裁判、重复采样与盲评（2026-12-18 工具）

正式评分前先做严格模型探针；非空文本不等于答案，当前 AstrBot 在上游失败时可能返回固定错误说明：

```powershell
python bench/rag/eval_probe.py --out bench/rag/results/phase2-<日期>/probe.json
```

冻结快照（原始上下文进忽略目录 `bench/rag/runs/`，不提交群聊原文）：

```powershell
$env:QQAI_TOKEN = "<ADMIN_JWT>"
python bench/rag/eval_prepare.py --out-dir bench/rag/runs/phase2-<日期>/snapshot
python bench/rag/eval_answer.py --prepared bench/rag/runs/phase2-<日期>/snapshot/contexts.jsonl `
  --run-dir bench/rag/runs/phase2-<日期>/primary --workers 4 --repeats 3 `
  --modes none,full,rag,rag_plain `
  --answer-model opencodego/deepseek-v4.1-flash --judge-model <实际可用的独立裁判>
```

- `selected_provider` 是完整 provider 实例 id；探针必须检查合规短回复，失败长文本标成 `provider_failure_text`。
- `eval_answer.py --resume` 按 `(id,mode,run)` 跳过成功样本、重试错误样本；CSV 区分 `answer_status/judge_status`，失败保守记0。完整答案不截断。
- `eval_rejudge.py` 对已保存完整回答换裁判，不重新生成；`answer_sha256` 必须对应。
- `eval_stats.py` 先题内聚合，再报重复标准差与跨度≥2题数。`eval_judge_agreement.py` 报同一回答上两裁判的二次加权 kappa 与配对分数差。
- `eval_review.py` 分层匿名抽样，隐藏方案、模型、轮次、自动分；空白回收表合并后仍为 `pending_human`，不算人工结果。

2026-12-18 实跑：首次探针遇上游403与失效回退源，严格拒绝错误文本后重试，三个模型均通过。冻结100题后
完成1200条回答（4×100×3）与GPT‑6 Luna独立复评，1200条零失败、回答哈希逐条一致；同源DeepSeek复评
也全部成功。独立裁判下 RAG 4.09、全量2.66、无检索1.60、仅锚点3.97；同源给RAG 4.41，对同一回答高估
0.32分。邻域 RAG−仅锚点 +0.12，95% CI [+0.04,+0.20]，p=0.00700，满足预设维持开启规则；效应小、
22/100题平均分退化，良好率差CI跨0。人工盲评30条已匿名分层生成，`human-review.json`状态为
`pending_human`（0/30），未把模型评分当人工结果。产物在 `bench/rag/results/phase2-20261218/`，
完整表、局限和复现命令见 `doc/RAG-独立评测报告.md`。
