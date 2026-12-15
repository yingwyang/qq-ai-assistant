# 第 5 章 实验与结果分析（RAG 素材稿）

> 数据采集时间：2026-12-14（Asia/Shanghai）。所有数字来自仓库内 `bench/rag/results/` 的实测产物，未做人工修饰。

## 5.1 实验环境与数据

- 系统：`qq-ai-assistant`（Spring Boot 3.2 + MySQL 8 + RabbitMQ + Vue 3），AstrBot 4.28.x 作为 LLM 网关；检索侧使用本地 FastAPI embedding sidecar（CPU 推理，`BAAI/bge-small-zh-v1.5`，512 维）。
- 语料：QQ 群 `1121567934` 的历史消息；截至采集时，有效文本消息已索引约 **11,532 条**（切片 11,549 个），另有约 298 条过短/占位消息按规则跳过。
- 切分：512 字窗口、64 字重叠、每条最多 8 片；仅索引 `TEXT/AT/REPLY/APP` 类型，过滤纯图片路径/纯链接与非文本消息。
- 评测集：`bench/rag/questions.jsonl` 共 **100 题**，gold（参考答案消息 id）共 102 个，全部通过 `bench/rag/validate.py` 校验（存在、已索引、id/问题无重复）。题型分布：fact 66、decision 28、multi-hop 3、file 2、timeline 1。
- 生成模型/裁判模型：`opencodego/deepseek-v4.1-flash`（通过 AstrBot `/api/v1/chat` 调用）。

## 5.2 检索指标

对比两种检索策略：纯关键词（sidecar 下线后的降级路径）与混合检索（关键词 + 向量 + RRF，k=60，Top-5）。

| 方案 | Recall@5 | MRR@5 |
|---|---|---|
| 纯关键词 | 0.680 | 0.573 |
| **混合检索（本文方案）** | **0.910** | **0.737** |

![图 5-1 检索指标对比](assets/rag/fig5-1-retrieval.png)

按题型（混合检索）：decision 0.964、fact 0.879、file 1.000、multi-hop 1.000、timeline 1.000。

## 5.3 答案质量三组对照

对每题分别以三种上下文方式让同一模型作答，再由同一模型按 1–5 分评分（5=完全正确，≥4 记为“良好”）：

| 方案 | 平均分 | 良好率（≥4） | 说明 |
|---|---|---|---|
| 无检索（w/o RAG） | 1.49 | 6.0% | 直接让模型回答，无群聊上下文 |
| 全量拼接（Full-context） | 3.13 | 51.0% | 与 gold 同一天的群消息全量拼接，12000 字上限 |
| **RAG（本文方案）** | **4.39** | **85.0%** | 混合检索 Top-5 证据块，提示“仅依据群记录” |

![图 5-2 三种方案的答案质量](assets/rag/fig5-2-answer-quality.png)

结论：在同样受 12000 字上下文上限约束的情况下，RAG 通过按相关性挑选证据，明显优于全量拼接（4.39 vs 3.13），更显著优于无检索（1.49）。

> 数据为 2026-12-15 全量复测（修订后 100 题、2.43 万条语料、默认混合检索 + 向量缓存、sidecar 在线）；300 条结果（600 次模型调用），0 错误，详情见 `doc/RAG-第5章.md` 5.3。

## 5.4 检索延迟

对 100 题各请求 `/api/kb/search` 3 次（先预热 3 次），共 300 次采样：

| 指标 | 数值 |
|---|---|
| P50 | 1357.29 ms |
| P95 | 1711.08 ms |
| 均值 | 1383.96 ms |
| 最大值 | 2028.50 ms |

![图 5-3 混合检索耗时分布](assets/rag/fig5-3-latency.png)

检索 P95（约 1.71 s）低于计划的 3 s 目标；该耗时不含 LLM 生成耗时。

## 5.5 端到端验证

- 对话链路：`POST /api/astrbot/send`（`useKb=true`，群 `1121567934`，问“丢番图方程为什么没人做？”）返回 `status=ok`、`citations=5`，回答依据群内「水龙吟」的发言并带 `[1]`–`[5]` 引用。
- 群日报（P1）：群 `1121567934` 2026-12-14 日报生成成功（802 条消息），日志确认附带 3 条历史片段。
- 六维分析（P2）：`/api/astrbot/analyze` 实测附带 3 条历史片段，接口正常返回。

## 5.6 局限性

1. 评测题由已索引消息自动构造，尚未经过人工逐题复核；gold 已做存在性与索引校验。
2. 答案裁判与作答模型同源（`deepseek-v4.1-flash`），存在自评偏置；后续可加人工抽检。
3. 仅单群、单时间点；评测期间群消息持续写入，索引增长会造成不同轮次的 Recall/MRR 有小幅波动（多次运行 hybrid Recall@5 在 0.90–0.93 间）。
4. 检索阶段为应用内对群向量全量余弦计算，延迟随群规模线性增长；后续可加向量索引或缓存。

## 5.7 复现命令

```powershell
python bench/rag/validate.py
$env:QQAI_TOKEN = "<ADMIN_JWT>"
python bench/rag/eval.py --file bench/rag/questions.jsonl --out bench/rag/results/100-hybrid.csv
python bench/rag/bench_latency.py --runs 3 --out bench/rag/results/latency.csv
python bench/rag/eval_answer.py --limit 100 --workers 8 --out bench/rag/results/answer-eval-100.csv
python bench/rag/make_charts.py
```
