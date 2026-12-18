# RAG 独立评测阶段报告（独立裁判受阻）

> 日期：2026-12-18。状态：**评测工具与证据快照已完成；独立裁判模型在当前环境不可用，预定主实验未完成。**
> 本报告不把同源自评、试跑或预期数字写成独立裁判结果；生产邻域默认开关不依据本报告的探索性数据更改。

## 1. 本阶段目的

旧实验 `answer-eval-100-v2` 是单次作答、同一 DeepSeek 模型自评。新增 bootstrap 区间只描述题间抽样稳定性，
不能消除自评偏差。本阶段按预定方案先验证独立裁判可用性，再对冻结证据做重复采样、同答案复评和邻域 A/B。

## 2. 已完成的评测基础设施

| 文件 | 作用 |
|---|---|
| `bench/rag/eval_prepare.py` | 每题只抓一次 Top-5，同一命中数组派生只锚点 `rag_plain` 与锚点+去重邻域 `rag`，另存 `full` 上下文和 gold |
| `bench/rag/eval_answer.py` | 冻结快照输入、完整回答、显式作答/裁判状态、上下文/回答哈希、耗时、有限重试、逐条落盘与 `--resume`；旧默认三组命令保留 |
| `bench/rag/eval_rejudge.py` | 对已保存完整回答复评，不重新生成；绑定 `answer_sha256`，支持检查点 |
| `bench/rag/eval_stats.py` | 保留按题聚合的 bootstrap 与配对检验，新增题内重复标准差、分数跨度、不稳定题号 |
| `bench/rag/eval_judge_agreement.py` | 同答案上两裁判的均值差区间、完全/相邻一致率、二次加权 kappa |
| `bench/rag/eval_review.py` | 固定种子分层匿名盲评表及回收统计；未回收明确为 `pending_human` |
| `bench/rag/eval_probe.py` | 以严格“只输出 OK”校验模型真实回复，拒绝回落后返回的错误长文本 |
| `bench/rag/test_eval_phase2.py` | 快照两模式、完整回答、错误分类、续跑、重复波动、一致性和盲评测试 |

**模型路由修正**：AstrBot 4.28 的 `selected_provider` 必须是完整 provider 实例 id（如
`opencodego/deepseek-v4.1-flash`），`selected_model` 才是短模型名。旧 `eval_answer.py` 只传来源名
`opencodego`，在本机新探针中会被回退到失效默认源；现已修正并以 `/api/astrbot/models`、AstrBot
`provider_stats` 及严格回复探针交叉核对。

离线 Python 标准库单测 `test_eval_*.py`：**21 项通过**。真实小规模验收（6 题×4 模式=24 条，DeepSeek
作答并由 DeepSeek 同源自评）24 条回答与24条评分均成功，最长回答691字（旧脚本会截为500）；
该试跑只验证流水线，不进入论文质量结论。

## 3. 冻结快照

原始快照位于本地忽略目录 `bench/rag/runs/phase2-20261218/snapshot/`，不提交群聊原文。

| 项目 | 实际值 |
|---|---|
| 题目 | 100，单群 `1121567934`，108 条 gold 引用 |
| Top-K | 5 |
| `ragEmpty` | 0 |
| 同一批命中新增邻域消息合计 | 1983 条，平均19.83条/题 |
| 目标群有效消息 | 46710 |
| 目标群向量行 | 38835 |
| 全库向量行 | 171202 |
| `contexts.jsonl` SHA-256 | `50dac9688be00dbcdd7ae2bfef3298031b371423f456f2f7510716769186a61f` |
| `questions.jsonl` SHA-256 | `8c6f093b083cfae52a83893bbab95cfa00bc1f46b76d97f855cf8fe80b629664` |

`rag_plain` 与 `rag` 来自同一次检索响应，唯一差别是按生产规则追加去重邻域，
因此后续 A/B 不混入抓取期间新消息入库或两次检索的排名波动。

## 4. 独立裁判门禁：未通过

在正式主实验前使用真实 AstrBot 调用，要求严格输出 `OK`。证据：`bench/rag/results/phase2-20261218/probe.json`。

| 模型 | 角色 | 严格探针 | 证据 |
|---|---|---|---|
| `opencodego/deepseek-v4.1-flash` | 作答 / 同源复评 | 通过：返回2字符 `OK` | 约2.1秒 |
| `opencodego/gpt-6-luna` | 预定独立主裁判 | **未通过**：返回1639字符错误模板，非答案 | AstrBot 日志 HTTP 403 `Model access is disabled ... in this workspace`，随后回退到失效 SiliconFlow 默认源并返回401 |
| `opencodego/claude-haiku-5-5` | 预定备选独立裁判 | **未通过**：返回相同错误模板 | 同样 HTTP 403 模型未对当前 workspace 开放，回退源无效 |

另外抽查 OpenCodeGo 其他已启用模型也未获得合规回复；日志显示多数被 workspace 禁用、个别受地区限制。
SiliconFlow 已配置来源的旧凭据返回401。因此目前只有 DeepSeek 一个可用模型，不满足独立性要求。

失败时 AstrBot 可能以 HTTP 200 返回固定错误说明，而非真实答案；新代码已识别为提供方故障。
旧式仅判断非空或从长文本抓任意数字的做法，会把错误文本误当合法评分，故未运行预定主实验。

## 5. 实验结果与结论边界

- **独立裁判主实验**：未完成，不能报告“已消除自评偏差”或新的独立平均分。
- **同源复评偏差**：未完成，不把旧同源单次结果和新探索性结果混成独立表。
- **重复采样**：工具、冻结快照和真实试跑就绪。为验证长批次与保留可复评的回答，实际产生了639条同源
  DeepSeek 作答及自评（1200条预定键中的639条，161/160/159/159，按 none/full/rag/rag_plain；639条回答
  与639条自评均成功、无损坏检查点，52题的四模式×3齐全）。该批次在独立裁判门禁失败后停止，未凑满预定
  设计、未做质量显著性结论，不代替独立重复实验；完整回答保存在忽略目录供以后由有效独立裁判直接复评。
- **邻域扩展 A/B**：尚无符合预定主裁判口径的正式结果，不改 `kb.retrieval.neighbor-expansion-enabled` 默认值。
- **人工盲评**：工具与离线测试完成；正式30条来自独立主实验，主实验未完成时不冒充最终盲评样本。

## 6. 恢复条件与复现命令

需要管理员在 OpenCodeGo 工作区开放 `gpt-6-luna` 或 `claude-haiku-5-5` 的访问权限，或在 AstrBot 中配置
另一个实际可调用、不同厂商的裁判模型。修改项目代码或改投另一个 DeepSeek 模型不能提供独立性。

恢复后先重跑探针，三个模型都严格输出 `OK` 才开始正式评分：

```powershell
python bench/rag/eval_probe.py --out bench/rag/results/phase2-20261218/probe.json
```

作答批次已有完整回答检查点时（当前探索批次为 `self-repeated/primary.jsonl` 639条，尚未汇总成 CSV），
独立裁判恢复后先用 `--resume` 续满1200条并产出 `primary.csv`，再直接复评：

```powershell
python bench/rag/eval_answer.py --prepared bench/rag/runs/phase2-20261218/snapshot/contexts.jsonl `
  --run-dir bench/rag/runs/phase2-20261218/self-repeated --workers 4 --resume --repeats 3 `
  --modes none,full,rag,rag_plain `
  --answer-model opencodego/deepseek-v4.1-flash --judge-model opencodego/deepseek-v4.1-flash
python bench/rag/eval_rejudge.py `
  --answers bench/rag/runs/phase2-20261218/self-repeated/primary.csv `
  --prepared bench/rag/runs/phase2-20261218/snapshot/contexts.jsonl `
  --judge-model opencodego/gpt-6-luna --tag independent `
  --run-dir bench/rag/runs/phase2-20261218/self-repeated --workers 4 --resume
python bench/rag/eval_stats.py `
  --file bench/rag/runs/phase2-20261218/self-repeated/rejudge-independent.csv `
  --reference rag `
  --out-json bench/rag/results/phase2-20261218/independent.stats.json `
  --out-md bench/rag/results/phase2-20261218/independent.stats.md
```

同源复评与本批回答的哈希核对：

```powershell
python bench/rag/eval_judge_agreement.py `
  --primary bench/rag/runs/phase2-20261218/self-repeated/primary.csv `
  --rejudge bench/rag/runs/phase2-20261218/self-repeated/rejudge-independent.csv `
  --out-json bench/rag/results/phase2-20261218/judge-agreement.json `
  --out-md bench/rag/results/phase2-20261218/judge-agreement.md
```

该工具差值固定为 `--rejudge − --primary`；此处 primary 为同源分数、rejudge 为独立分数，
因此正差值表示独立裁判更宽松，负差值表示更严格。正式主表应以独立裁判复评文件为准，旧同源表单列仍标“单次同源”。

## 7. 仍待外部条件恢复的完成项

独立模型显著性结论、同答案裁判偏差数值、完整盲评回收统计、邻域默认开关决定和对应第5章新表仍待有效独立
模型权限；未绕开上游付费/权限限制，也未用当前唯一可用模型替代独立裁判。
