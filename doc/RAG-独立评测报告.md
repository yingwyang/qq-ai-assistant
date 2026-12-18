# RAG 独立裁判、重复采样与邻域质量 A/B 报告

> 日期：2026-12-18。状态：**自动实验完成；人工盲评表已生成，回收评分为 0/30，待第二人独立填写。**
> 原始上下文、完整回答与匿名映射含真实群聊，只保存在本地 `bench/rag/runs/phase2-20261218/`（Git 忽略）；本报告与结果 JSON/Markdown 不含群聊原文。

## 1. 实验设置与防漂移措施

- 题集：单群 `1121567934` 的100道真实问题（108条 gold 引用），未增删改题。
- 作答模型：`opencodego/deepseek-v4.1-flash`；独立主裁判：`opencodego/gpt-6-luna`；同源对照裁判：`opencodego/deepseek-v4.1-flash`。
- 正式调用前严格探针：要求只输出 `OK`。最终三个模型均通过（`probe.json`；首次探针曾遇到上游403访问限制及失效默认源，恢复后重试通过，未用失败文本评分）。
- 修复 AstrBot 路由：`selected_provider` 传完整 provider 实例 id、`selected_model` 传短模型名；同时识别上游失败时以 HTTP 200 返回的固定错误长文本，标为提供方故障。
- 冻结输入：每题只检索一次 Top-5，从同一响应生成 `rag_plain`（仅锚点）与 `rag`（同批锚点+去重邻域）；`full` 为 gold 当天消息，`none` 无证据。所有作答只读冻结快照，不再访问实时检索。
- 快照时目标群有效消息 **46,710**、目标群向量 **38,835**，全库向量171,202；Top-K=5，平均新增邻域19.83条/题。`contexts.jsonl` SHA-256 为 `50dac968…6a61f`，题集哈希与完整字段见本地 `snapshot/manifest.json`。
- 每种输入100题×3次独立回答，共 **1,200条回答**；每条由GPT再独立评分，共1,200条；同一批回答也全部由DeepSeek同源自评。回答、独立评分、同源自评错误均为 **0**。完整回答最长981字，39条超过旧脚本的500字截断线；1,200个回答哈希中1,191个互异。
- 推断单位是**题**：同题三次先在题内求平均，再做20,000次按题 bootstrap 与配对符号翻转随机化（seed `20261218`），n=100；不是把1,200条观测当独立样本。

## 2. 独立裁判答案质量

| 方案 | 题数 | 观测/失败 | 平均分 | 平均分95% CI | 良好率(≥4) | 良好率95% CI | 题内重复标准差 | 分数跨度≥2题数 |
|---|---:|---:|---:|---|---:|---|---:|---:|
| 无检索 `none` | 100 | 300/0 | 1.60 | [1.43,1.78] | 8.3% | [4.0%,13.3%] | 0.202 | 9 |
| 全量拼接 `full` | 100 | 300/0 | 2.66 | [2.39,2.94] | 44.3% | [35.3%,53.7%] | 0.230 | 8 |
| 仅锚点 `rag_plain` | 100 | 300/0 | 3.97 | [3.76,4.16] | 81.7% | [74.7%,88.3%] | 0.299 | 6 |
| 生产RAG `rag` | 100 | 300/0 | **4.09** | [3.88,4.27] | **82.7%** | [75.3%,89.3%] | 0.253 | 2 |

独立裁判下，以RAG为参照的同题配对差：RAG−无检索 **+2.49**，95% CI **[+2.21,+2.76]**，p=0.00005；RAG−全量拼接 **+1.42**，95% CI **[+1.10,+1.75]**，p=0.00005。区间与p值只描述这批题上的抽样稳定性，裁判本身不是标准答案。

## 3. 同源自评与重复采样稳定性

同一批新回答由DeepSeek自评：`none`平均1.56/良好率6.3%，`full`3.10/52.0%，`rag`4.41/88.0%，`rag_plain`4.31/83.7%，均0错误。与旧单次同源RAG 4.39/85.0%接近，说明重复采样下的平均表现稳定；独立裁判的新均值4.09低于同源4.41，但RAG仍明显领先其余基线。

| 同源评分 | 平均分95% CI | 同源良好率 | 同源题内标准差 | 跨度≥2题数 |
|---|---|---:|---:|---:|
| none | 1.56[1.40,1.74] | 6.3% | 0.243 | 5 |
| full | 3.10[2.76,3.44] | 52.0% | 0.243 | 7 |
| rag | 4.41[4.20,4.59] | 88.0% | 0.246 | 5 |
| rag_plain | 4.31[4.10,4.50] | 83.7% | 0.278 | 12 |

三次重复并非完全相同：例如独立裁判下RAG只有2题的三次评分跨度达到2分及以上，目标模式较稳定，但仍有采样波动；无检索9题、全量8题、仅锚点6题出现较大跨度。不能把一次高分或一次低分当作确定质量。

## 4. 同答案的裁判偏差

同一回答哈希经逐条核对，DeepSeek与GPT看到完全相同回答。差值定义为GPT−DeepSeek（正=独立裁判更宽松，负=同源更宽松）。

| 范围 | 配对数 | DeepSeek均值 | GPT均值 | 平均分差[95% CI] | 完全一致 | ±1分内 | 二次加权kappa |
|---|---:|---:|---:|---|---:|---:|---:|
| 总体 | 1200 | 3.35 | 3.08 | **−0.27[−0.31,−0.23]** | 58.3% | 96.0% | 0.896 |
| none | 300 | 1.56 | 1.60 | +0.04[−0.03,+0.10] | 72.3% | 98.3% | 0.823 |
| full | 300 | 3.10 | 2.66 | −0.44[−0.52,−0.36] | 51.0% | 94.0% | 0.877 |
| rag | 300 | 4.41 | 4.09 | **−0.32[−0.40,−0.25]** | 59.0% | 96.0% | 0.758 |
| rag_plain | 300 | 4.31 | 3.97 | −0.34[−0.43,−0.26] | 51.0% | 95.7% | 0.739 |

总体二次加权kappa 0.896、96.0%评分相差不超过1分，说明两裁判排序和容忍度总体较一致；但平均绝对分并非等价：DeepSeek对全量拼接和中高质量RAG更宽松，对无检索几乎无差。故旧“同源裁判4.39”不能直接写成独立裁判分；独立结果4.09更保守。两个LLM裁判仍可能共享题面/措辞偏好，这不等于人类金标准，也未消除所有共同偏差。

## 5. 邻域扩展独立配对 A/B 与产品决策

两模式在相同快照、相同锚点、相同模型与提示词模板上各作答300次；只有是否追加去重邻域不同。

- 独立裁判：仅锚点3.97 → RAG带邻域 **4.09**；平均分差 `rag−rag_plain` **+0.12**，95% CI **[+0.04,+0.20]**，配对随机化 **p=0.00700**。
- 按每题三次平均作配对比较：**40题改善、38题持平、22题退化**（差值阈值1e-9）。
- 良好率：81.7%→82.7%，差 **+1.0个百分点**，95% CI **[−2.7%,+4.7%]**，跨0，不能宣称良好率同步显著提升。
- 同源探索性复现方向一致：4.31→4.41，差值 **+0.10**，CI **[+0.03,+0.18]**，p=0.00800；其良好率差+4.3个百分点 CI[+1.3,+7.3]属于同源口径，不能替代独立裁判的良好率结论。
- 效应量属于**小幅改善**（约0.12分，满分5），伴随22/100题平均分退化；证据支持保留邻域，不支持将其宣传为大幅提质。答案平均字符数带邻域139.3、仅锚点130.6，属于描述量；回答耗时受评测并发/上游排队影响，不作效率显著性结论。两模式独立裁判、同源自评判错误均为0。

**预设规则**：独立裁判 `rag−rag_plain` 平均分差>0且95% CI下限>0，维持默认开启；区间跨0则保守关闭。本次点估计+0.12、CI下限+0.04，满足“维持开启”。故**不改生产代码，`kb.retrieval.neighbor-expansion-enabled` 默认仍为true**。该结论仅针对本题集与当前模型/提示词，不保证每个群或每次回答更好。

## 6. 人工盲评：表已生成，待回收

- `eval_review.py` 从独立评分回答中按自动分数低(1–2)/中(3)/高(4–5)三层各随机抽10条，seed `20261218`，匿名编号后随机排序；实际覆盖 none 10、full 7、rag_plain 8、rag 5；自动分计数为1分7条、2分3条、3分10条、4分9条、5分1条。
- 匿名表仅含：编号、问题、gold参考、完整回答、空白人评栏（1–5分、严重错误、引用无依据、备注），**不含方案、模型、重复轮次、自动分数、哈希**。隐藏映射与原始表保存在忽略运行目录，勿将映射交给评审者。
- `human-review.json` 明确记录 `expected=30, completed=0, status=pending_human`。未填写不算人工结果，目前不报告人工一致率/kappa。
- 由熟悉题群的第二人独立填写 `bench/rag/runs/phase2-20261218/self-repeated/review-blind-30.csv` 后，运行 `eval_review.py --filled <已填表> --key <隐藏映射> --out-json bench/rag/results/phase2-20261218/human-review.json` 即可计算一致率、加权kappa、严重错误/无依据引用数量；部分回收会标 `partial`。

## 7. 产物与复现

- `bench/rag/results/phase2-20261218/independent.stats.json/.md`：独立评分主表与配对统计。
- `neighbor-ab.stats.json/.md`：以仅锚点为参照的邻域A/B（含p、CI）；`judge-agreement.json/.md`：同答案裁判一致性；`self-repeated.stats.json/.md`：同源重复结果；`summary.json`：各模式完整度、分数分布、回答长度、耗时、40/38/22与决策。
- `probe.json`、`review-status.json`、`human-review.json`：最终门禁通过、匿名表已生成、人评待回收。
- 本地忽略产物：快照 `snapshot/contexts.jsonl`、`snapshot/manifest.json`；回答 `self-repeated/primary.csv` 与逐条检查点 `primary.jsonl`；独立复评 `rejudge-independent.csv` 与检查点；匿名表 `review-blind-30.csv`、隐藏键 `review-key-30.json`。

```powershell
# 作答与同源对照（1200条；可断点续跑，换裁判不能复用另一裁判的评分）
python bench/rag/eval_answer.py --prepared bench/rag/runs/phase2-20261218/snapshot/contexts.jsonl `
  --run-dir bench/rag/runs/phase2-20261218/self-repeated --workers 4 --resume --repeats 3 `
  --modes none,full,rag,rag_plain --answer-model opencodego/deepseek-v4.1-flash --judge-model opencodego/deepseek-v4.1-flash
# GPT独立复评同一批完整回答（对已有检查点续跑）
python bench/rag/eval_rejudge.py --answers bench/rag/runs/phase2-20261218/self-repeated/primary.csv `
  --prepared bench/rag/runs/phase2-20261218/snapshot/contexts.jsonl --judge-model opencodego/gpt-6-luna `
  --tag independent --run-dir bench/rag/runs/phase2-20261218/self-repeated --workers 4 --resume `
  --modes none,full,rag,rag_plain
python bench/rag/eval_stats.py --file bench/rag/runs/phase2-20261218/self-repeated/rejudge-independent.csv `
  --reference rag --seed 20261218 --out-json bench/rag/results/phase2-20261218/independent.stats.json `
  --out-md bench/rag/results/phase2-20261218/independent.stats.md
python bench/rag/eval_stats.py --file bench/rag/runs/phase2-20261218/self-repeated/rejudge-independent.csv `
  --reference rag_plain --seed 20261218 --out-json bench/rag/results/phase2-20261218/neighbor-ab.stats.json `
  --out-md bench/rag/results/phase2-20261218/neighbor-ab.stats.md
python bench/rag/eval_judge_agreement.py --primary bench/rag/runs/phase2-20261218/self-repeated/primary.csv `
  --rejudge bench/rag/runs/phase2-20261218/self-repeated/rejudge-independent.csv `
  --out-json bench/rag/results/phase2-20261218/judge-agreement.json `
  --out-md bench/rag/results/phase2-20261218/judge-agreement.md
python -m unittest discover -s bench/rag -p "test_eval_*.py" -v
```

## 8. 局限

仍为单群、100题、五个类型不均衡（多跳3/文件2/时间线1），不能外推所有群；三个重复只估计有限采样波动，不等同任意温度下稳定性；独立GPT裁判缓解了同源自评偏高，但LLM评分不是人类真值，且可能出现对答案长度/格式的偏好；快照冻结避免语料漂移但也固定了当天检索排名；邻域收益小且异质，22题退化，应结合失败样例与人工复核决定是否按群/题型进一步调参。
