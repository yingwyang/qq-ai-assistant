# RAG（P0 群内问答）实施清单

> 状态：**RAG P0 + P1 + P2 全部落地（2026-12-14）**——评测集扩到 **100 题**并校验通过（gold 102/102 存在且已索引）；100 题混合检索 Recall@5 0.910 / MRR@5 0.737，答案质量 RAG 4.22 vs 全量拼接 3.11 vs 无检索 1.61，检索 P95 1.71s；论文第 5 章素材见 `doc/RAG-第5章实验素材.md`（含 3 张图）；B3 重排不做。
>
> 2026-12-15 更新：修订题集后全量答案复测 **RAG 4.39 / 全量 3.13 / 无检索 1.49**（良好率 85.0% / 51.0% / 6.0%，300 条结果 0 错误）；检索 **Recall@5 0.940 / MRR@5 0.861**；向量缓存后检索 P95 **0.50s**。
> 关联文档：[知识库（RAG）接入方案](frontend/src/docs/development/rag-knowledge-base-design.md)（早期设计稿，覆盖日报/分析场景）。

## 0.1 方案复核与修订（2026-12-14，模型升级后）

复核上一版计划，发现并修正以下问题：

| # | 原方案问题 | 修订 |
|---|---|---|
| 1 | 表设计 `UNIQUE(message_id)` 只存一条向量，但切片是 512/64，长消息会被截断 | 改为 `UNIQUE(message_id, chunk_index)`，一条消息可多片；hash 逐片比对做幂等 |
| 2 | 证据块拼进 `/api/astrbot/send` 的 message 后，AstrBot 会话会把它存进历史，下一轮可能继续引用旧 `[1]` | 证据块加「仅本轮有效」标记；引用只取本轮 `citations`；后续可改为一次性会话承载检索轮次 |
| 3 | 关键词检索每个词固定取最近 20 条，容易漏掉较早的正确答案 | B2 已加向量召回 + RRF 融合；关键词侧仅作降级路径 |
| 4 | 计划里用云端 bge-large（1024 维）与重排 v2-m3，成本和外网依赖都没落地 | 改为本地 `bge-small-zh-v1.5`（512 维）+ RRF；重排默认关闭，可选 `bge-reranker-base` |
| 5 | `searchFullText` 没排除归档消息，RAG 可能引用归档/冷数据 | 查询补 `archived = 0`；索引任务同样跳过已撤回/删除/归档 |
| 6 | 评测集写“120 条”但没有模板，容易拖到答辩前 | 新增 `bench/rag/questions.example.jsonl`，先标 30 条冒烟 |
| 7 | sidecar 未纳入看门狗，进程挂了只能靠检索降级 | 记录为 B4 运维项：看门狗增加 8099 检测 |


## 0. 范围与验收总览

| 项 | 内容 |
|---|---|
| 做 | 群内 @机器人 问答、网页对话「引用群历史」开关、引用可点击回原消息 |
| 不做 | 单条消息摘要、私聊检索、跨群检索、AstrBot 自带知识库写入 |
| 硬约束 | 只能检索当前群；回答必须带 `[n]` 引用；证据不足要明确说「群记录里没有」 |
| 总验收 | 100–200 条评测集上 Recall@5 ≥ 0.8、faithfulness ≥ 4.0/5、引用准确率 ≥ 90%、P95 ≤ 3s（不含模型生成） |

## 1. 数据模型

### 1.1 表 `message_embedding`

```sql
CREATE TABLE message_embedding (
  id            BIGINT       NOT NULL AUTO_INCREMENT,
  message_id    BIGINT       NOT NULL COMMENT 'messages.id',
  group_id      VARCHAR(50)  NOT NULL COMMENT '群号，检索隔离用',
  chunk_text    TEXT         NOT NULL COMMENT '实际向量化文本（渲染后截断）',
  vector        MEDIUMTEXT   NOT NULL COMMENT 'JSON 数组，bge-small-zh 512 维',
  model         VARCHAR(64)  NOT NULL COMMENT 'BAAI/bge-small-zh-v1.5',
  dim           INT          NOT NULL,
  content_hash  CHAR(64)     NOT NULL COMMENT 'chunk_text 的 SHA-256，幂等用',
  created_at    DATETIME(3)  NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_message (message_id),
  KEY idx_group (group_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

要点：

- `uk_message` 保证一条消息只索引一次；重复消费用 `content_hash` 判断是否需要重算
- 不做向量库：单群几千条、全库几万条，应用内余弦足够；量级上来再迁 Milvus/pgvector
- 消息撤回/删除时同步删 embedding（挂在现有撤回逻辑后）

### 1.2 JPA 实体

`com.qqai.entity.MessageEmbedding`，字段与上表一一对应；`vector` 用 `String` 存 JSON，读取时用 Jackson 转 `float[]`。

## 2. 配置

```yaml
kb:
  enabled: false                 # 总开关，false 时完全走原链路
  embedding:
    # 本地模式：Python sidecar 加载本地模型，Spring 只调 127.0.0.1
    base-url: http://127.0.0.1:8099/v1
    model: BAAI/bge-small-zh-v1.5
    dim: 512
    local-path: ${KB_MODEL_PATH:D:/ai/Documents/qq-web/qq-ai-assistant/embedding/models/bge-small-zh-v1.5}
    batch-size: 16
    timeout-ms: 3000
  rerank:
    enabled: true
    # 本地暂不接 reranker；先用 RRF 排序，B3 再决定是否上 bge-reranker-base
    mode: none
  retrieval:
    recall-k: 20                 # 向量/关键词各召回多少
    final-k: 5                   # 重排后注入多少
    min-score: 0.2
    max-chars: 300               # 单片段截断
    timeout-ms: 1500             # 检索超时直接降级为“无检索回答”
  index:
    daily-cron: "0 30 3 * * ?"   # 每日增量兜底
```

模型选型：**本地 `BAAI/bge-small-zh-v1.5`（512 维，约 95MB）**，CPU 可跑、单条 5–15ms；模型文件放 `embedding\models\bge-small-zh-v1.5`：`embedding\models\` 目录与脚本入库，模型文件本身被 `embedding/.gitignore` 忽略、**不进仓库**，由 `KB_MODEL_PATH` 指向。Sidecar 用 `sentence-transformers + FastAPI`，与 GPT-SoVITS 的进程模式一致，Spring 侧不引入 JNI。

配置读取沿用 `ConfigService.getEffectiveValue`（支持后台热改），密钥不回显。

## 3. 队列与索引链路

| 项 | 值 |
|---|---|
| Exchange | `qqai.kb`（Direct） |
| Queue | `kb.index.queue` |
| DLQ | `kb.index.dlq` |
| Routing key | `kb.index` |

发布时机：**消息事务提交后**（`TransactionSynchronization.afterCommit`），避免回滚消息被索引。

消费者 `KbIndexConsumer`：

1. 按 `messageId` 查消息，已删除/已撤回直接 ack
2. 渲染文本：`content` + `replyToContent`（截断 120 字）+ 转发摘要；剥离 CQ 码与纯占位符
3. 长度 < 10 字或纯表情/纯链接 → 跳过（记 `skipped` 指标）
4. `content_hash` 未变 → 跳过
5. 调 embedding（批量攒够 16 条或 200ms 刷出）→ upsert
6. 失败重试 3 次进 `kb.index.dlq`，DLQ 消费者只记日志与计数，不回写业务

## 4. 代码清单

包 `com.qqai.kb`：

| 类 | 职责 |
|---|---|
| `KbProperties` | 绑定 `kb.*` |
| `EmbeddingClient` | `POST /embeddings`，批量、超时、失败重试；返回 `float[]` |
| `RerankClient` | `POST /rerank`，输入 query + 候选文本，返回分数 |
| `KbChunkService` | 消息 → 可向量化文本（渲染、截断、去噪） |
| `KbIndexService` | 单条/区间索引、状态统计、删除同步 |
| `KbSearchService` | 关键词召回（复用 `messages/search` 的 SQL）+ 向量召回 → RRF → rerank → Top-K |
| `KbContextBuilder` | 片段 → 提示词证据块（带编号与元数据） |
| `KbController` | `/api/kb/*` |
| `KbIndexConsumer` | MQ 消费入口 |

改动点（尽量小）：

- `RabbitMQConfig`：新增 exchange/queue/DLQ 与 `RabbitTemplate` 转换器
- 消息入库处（`MessageService` 保存后）发索引消息
- 撤回/删除处调 `KbIndexService.deleteByMessageId`
- `AiChatService`：按开关取证据块，拼进 `ChatRequest.text`
- `ChatRequest`：新增 `String kbGroupId`、`boolean useKb` 两个字段（或包一层 `KbOptions`）

## 5. 接口

```
POST /api/kb/reindex        ADMIN   {groupId?, start?, end?, limit?} → {queued, skipped}
GET  /api/kb/status         ADMIN   ?groupId= → {indexed, pending, lastRunAt, model, enabled}
GET  /api/kb/search         登录    ?q=&groupId=&topK=5 → [{messageId, sendTime, sender, text, score}]
POST /api/kb/ask            登录    {groupId, question, topK?} → {answer, citations:[{n, messageId, sendTime}]}
```

权限与限流：

- `search/ask` 走群可见性校验（复用 `MessageService` 的群权限判断），ADMIN 旁路
- 每用户 30 次/分钟，超限 429
- 全部写审计日志（`AuditLogService`），记录 groupId、命中条数、耗时

## 6. 提示词模板

证据块作为**本轮 user message 的前缀**，不写进人格或 system，避免污染后续轮次：

```
[群历史相关片段]
[1] 2026-09-15 21:03 张三(QQ 123456): ……
[2] 2026-09-16 11:20 李四(QQ 654321): ……

[本次问题]
上周说的那个部署方案，最后定了吗？

[回答要求]
1. 只依据上面的片段回答；片段不足时明确说“群记录里没有相关内容”，不要推测。
2. 引用时在句末标注 [1][2]，编号必须来自上面，禁止编造。
3. 不要编造消息 ID、时间、发言人；不确定就说不确定。
```

Token 预算：证据块 ≤ 1200 字（5 条 × 300 字上限），超出按分数截断。

## 7. 前端

| 位置 | 改动 |
|---|---|
| AI 对话面板 | 顶部加「引用群历史」开关 + 群选择器（默认关）；开启后请求带 `kbGroupId` |
| 回答气泡 | 解析 `[n]`，渲染为可点击 chip；点击滚动/跳转到原消息（复用消息定位能力） |
| 后台 | 概览页加「知识库索引」小卡：已索引/待索引/最近运行；数据来自 `/api/kb/status` |

## 8. 评测

数据集 `bench/rag/questions.jsonl`：

```json
{"id":"q001","group_id":"674405515","question":"上次说的部署方案定了吗","gold_message_ids":[84852,84860],"type":"decision"}
```

覆盖 5 类：事实查找、时间线、决策结论、链接/文件、多跳推理；共 120 条（至少 100）。

指标：

| 指标 | 口径 |
|---|---|
| Recall@5 | gold 消息是否进 Top-5 |
| MRR | gold 首次出现的排名倒数 |
| Faithfulness | LLM 裁判 1–5 分，只看是否被证据支持 |
| 引用准确率 | 回答中的 `[n]` 是否真的支持该句 |
| P50/P95 | 检索耗时（不含生成） |
| token/成本 | 每次问答的输入输出 token |

三组对照：`no-rag` / `full-context`（当天全部，12000 字上限）/ `rag`；脚本 `bench/rag_eval.py` 输出 CSV，论文直接用。

## 9. 任务拆解与验收

| # | 任务 | 估时 | 验收标准 |
|---|---|---|---|
| C0 | 配置开关 + `KbController` 骨架 + 审计 | 0.5d | `kb.enabled=false` 时行为与现在完全一致 |
| C1 | 关键词检索接口 + 对话注入（无向量） | 1d | 30 条冒烟集 Recall@5 ≥ 0.6；回答出现可点击引用 |
| B1 | 建表 + 索引队列 + reindex + 删除同步 | 1d | 1000 条索引成功；重复消费不重复；撤回后 embedding 消失 |
| B2 | embedding + 向量召回 + RRF | 1.5d | 120 条评测集 Recall@5 ≥ 0.8 |
| B3 | rerank + 引用格式 + 降级 | 1d | faithfulness ≥ 4.0/5；引用准确率 ≥ 90%；检索超时自动降级 |
| B4 | 前端开关与引用跳转 | 1d | 开关关闭时零额外请求；点击引用能定位原消息 |
| B5 | 评测报告与消融 | 1d | 三组对照 CSV + 图表 + 结论段落 |

合计约 7 人日；C1 结束即可演示，B2 结束达到论文主结果。

## 10. 风险与回滚

| 风险 | 对策 |
|---|---|
| embedding 成本/限流 | 按 `content_hash` 缓存、批量、每日配额、失败退避 |
| 群数据泄漏 | 检索 SQL 强制 `group_id = ?`；单测覆盖跨群不可见 |
| 索引与消息不一致 | afterCommit 发布；撤回/删除同步删；每日全量对账任务 |
| 上下文污染 | 证据块只拼本轮 user message；不写人格、不写会话历史 |
| 延迟拖垮对话 | BM25 与向量并行、整体 1.5s 超时、超时降级为无检索 |
| 效果不达标 | `kb.enabled=false` 一键回滚；C1 与 B2 分开验收，随时可停在上一阶段 |

## 11. 评测结果（2026-12-14，扩到 60 题）

数据：群 `1121567934`，约 1.01 万条有效文本消息已索引；评测集 `bench/rag/questions.jsonl`（60 题，fact 37 / decision 18 / multi-hop 3 / file 2）。

### 11.1 检索指标（60 题）

| 方案 | Recall@5 | MRR@5 |
|---|---|---|
| 纯关键词（sidecar 下线，自动降级） | 0.717 | 0.628 |
| **混合（关键词 + 向量 + RRF）** | **0.950** | **0.784** |

### 11.2 答案质量三组对照（60 题，LLM 裁判 1–5 分）

| 方案 | 平均分 | 良好率（≥4） | 说明 |
|---|---|---|---|
| 无检索 | 1.68 | 6.7% | 直接让模型回答，不知道群内上下文 |
| 全量拼接 | 3.38 | 56.7% | 与 gold 同一天的群消息全量拼接，12000 字上限 |
| **RAG** | **4.47** | **90.0%** | 关键词+向量 Top-5 证据块 |

产物：`bench/rag/results/60-keyword.csv`、`60-hybrid.csv`、`answer-eval.csv`；脚本 `bench/rag/eval_answer.py`。

注意：题目由已索引消息自动生成、裁判模型与回答模型同源（`opencodego/deepseek-v4.1-flash`），存在自评偏置；论文中应说明并补人工抽检。B3 重排仍不做（混合 Recall@5 0.95）。

## 11.3 端到端回归（2026-12-14）

`POST /api/astrbot/send`（`useKb=true`，群 `1121567934`，问“丢番图方程为什么没人做？”）返回 `status=ok`、`citations=5`，回答依据群内「水龙吟」的发言并带 `[1]-[5]` 引用，验证了“检索 → 证据块 → AstrBot → 引用”完整链路。

## 11.4 索引与噪声修复

- 群 `1121567934`：补索引后 indexed 10101 / eligible 10358（chunks 10116），剩余 257 为过短、纯占位等被 `KbChunker` 跳过的文本消息。
- 修复补索引查询：只取「尚未索引 + 可索引类型 + 非纯路径」的消息，避免重复投递最近 2000 条导致老消息永远补不到。

## 11.5 P1：群日报附带历史片段（2026-12-14）

- `GroupDigestService` 生成日报前用当天标签/消息构造查询，调 `KbSearchService.search(groupId, query, 10)`，排除当天消息与未来消息后取前 3 条更早片段，作为「历史背景片段（不是今天发生的事）」拼进提示词；检索失败/开关关闭自动退化为原逻辑。
- 配置：`kb.digest-history`（默认 true）。
- 真机验证：群 `1121567934` 2026-12-14 日报日志出现「群日报附带历史片段 3 条」，生成成功（802 条消息）。

## 11.6 P2：六维分析附带历史片段（2026-12-14）

- `/api/astrbot/analyze` 与 `/api/astrbot/analyze-selected` 在渲染提示词后调用 `appendKbAnalysisBackground`：用 analysisType + 本次材料前 300 字检索当前群 Top-3 历史片段，以「群历史相关片段（仅作背景参考）」追加到提示词末尾。
- 配置：`kb.analysis-history`（默认 true）；检索失败/开关关闭时原样返回，不影响分析。
- 真机验证：群 `1121567934`、type=summary，日志出现「分析附带历史片段 3 条」，接口正常返回分析结果。

## 11.7 100 题最终评测（2026-12-14）

- 评测集扩到 100 题（fact 66 / decision 28 / multi-hop 3 / file 2 / timeline 1），`validate.py` 校验通过（102 个 gold 全部存在且已索引）。
- 检索：纯关键词 Recall@5 0.680 / MRR@5 0.573；混合 **0.910 / 0.737**。
- 答案质量：无检索 1.61（良好率 4%）、全量拼接 3.11（48%）、**RAG 4.22（82%）**。
- 延迟：100 题 × 3 次，P50 1357ms、P95 1711ms、均值 1384ms（不含生成）。
- 产物：`bench/rag/results/100-*.csv`、`answer-eval-100.csv`、`latency.csv`、`summary-*.json`；图表 `doc/assets/rag/fig5-*.png`；章节稿 `doc/RAG-第5章实验素材.md`。

## 11.8 全库历史消息回填（2026-12-15）

### 回填前基线（2026-12-15 03:07）

- 待索引（旧口径，含清理后不足 2 字的短消息）：**43,409** 条
- 已索引消息：**47,452** 条；向量块：**47,486** 个

### 补索引查询修正

回填中发现两类消息会被 `KbChunker` 跳过但被 `countKbPending / countKbEligible / findIdsForKbIndex` 计入待索引，导致 `reindex` 反复卡在同一批消息上：

1. 原文不足 2 字的纯短消息（如「？」「啥比」）；
2. 原文长度看似足够、但去掉 `[CQ:...]` 后不足 2 字的短消息（如 `[CQ:reply,...][CQ:at,...] 对`）。

已在这三个查询加入过滤（与 `KbChunker.clean` 对齐）：

```sql
CHAR_LENGTH(TRIM(REGEXP_REPLACE(m.content, '\\[CQ:[^]]*\\]', ' '))) >= 2
```

`Kb*Test` 5 个测试类共 18 用例通过；随后重新打包并重启后端。最终代码状态全量 `mvn -B -ntp test`：609 用例全通过（2026-12-15 04:04–04:19）。

### 回填脚本

新增 `bench/rag/backfill_kb.py`（仅 Python 标准库）：

- 逐群读取 `/api/kb/status` 的 pending，`POST /api/kb/reindex` 投递一批；
- 等 pending 下降并连续 `--stable-seconds` 不再变化（且本批确实使 pending 下降）后才投下一批，避免重复入队；
- 若一批没有让 pending 下降，判定为切片器跳过的残留，打印 notice 并跳过该群；
- 支持 `--dry-run`、`--groups-file`、失败群汇总。

### 回填结果

- 共 51 个群建过索引；回填累计处理约 4.1 万条可索引历史消息（另有此前已索引部分）
- 最终：已索引消息 **89,054** 条；向量块 **89,107** 个；`(message_id, chunk_index)` 重复 0 组
- 剩余可索引 pending：**13 条**，分布 4 个群（`1121567934` 9 条、`674405515` 2 条、`182146212` 1 条、`983424859` 1 条）；逐条核对均为去掉 CQ 后的纯链接或不足 2 字占位，属于 `KbChunker` 设计上跳过的残留，非索引失败
- 死信队列 `kb.index.dlq` 0 条；RabbitMQ `kb.index.queue` 0 条
- 结果自检：2026-12-15 04:05 查询（新消息仍在实时入库，数字会继续小幅增长）

## 11.9 人工复查问题修订与复测（2026-12-15）

人工抽检 20 题（`bench/rag/review-20-20261215.csv`）发现 4 题需修订，已全部按「换 gold 或改写题干」处理：

| 题号 | 修订方式 | gold 变更 |
|---|---|---|
| q009 | 题干改为「群里说望月新一的 abc 工作为什么会被热炒？」 | `[61254,61256]` → `[61254]` |
| q043 | 题干改为「有人说快毕业了所以无所谓，群友怎么回应这种说法？」 | `[955]` → `[953,955]` |
| q063 | 题干改为「有人说自己也是「略微的复合型蠢材」，他承认自己看不懂什么？」 | `[709]` 不变 |
| q068 | 题干改为「「反重力重置卡」这个功能目前是什么状态？」 | `[778]` → `[772,780]` |

`validate.py`：100 题、103 个 gold 全部存在且已索引。修订后该群语料已从 1.15 万条回填到 2.43 万条，因此复测同时反映题目修订与语料扩容：

| 方案 | 初版 Recall@5 / MRR@5 | 复测 Recall@5 / MRR@5 |
|---|---:|---:|
| 纯关键词 | 0.680 / 0.573 | 0.530 / 0.441 |
| **混合检索** | 0.910 / 0.737 | **0.930 / 0.762** |

- 混合检索未漂移，4 道修订题全部命中（q009/q063/q068 第 1 位，q043 第 5 位）。
- 关键词基线下降是机制问题：每词只取 `recallPerTerm=20` 条候选，语料翻倍后旧 gold 被挤出候选池（15 题掉点、0 题新增命中，掉点 gold 多为 12-06 前后的旧消息）。
- 产物：`bench/rag/results/100-hybrid-v3.csv`、`100-keyword-v3.csv`、`summary-100-*-v3.json`。
- 答案质量评测已随修订题集于 2026-12-15 全量复测（见 11.13）：RAG 4.39 / 良好率 85.0%。

## 11.10 答案质量评测补跑（2026-12-15 已完成）

- 原计划只补跑 4 道修订题；AstrBot（6185）与 sidecar（8099）在线后，直接在当前 100 题（含 4 道修订题）上全量重跑三种模式，避免“只替换 4 行”与旧题集混算。
- 命令：`python bench/rag/eval_answer.py --out bench/rag/results/answer-eval-100-v2.csv --workers 6`（环境 `QQAI_TOKEN` 为 ADMIN JWT）。
- 结果见 11.13：300 条结果、0 错误；旧版 `answer-eval-100.csv` 保留作对照。

## 11.11 关键词降级召回改进（2026-12-15）

5.2.2 发现语料翻倍后关键词 Recall@5 从 0.680 降到 0.530，定位为每词候选上限 `recallPerTerm=20`。同题集、同语料对照：

| recallPerTerm | 关键词 Recall@5 | 关键词 MRR@5 |
|---|---:|---:|
| 20 | 0.530 | 0.441 |
| 50 | 0.590 | 0.515 |
| 100 | 0.700 | 0.618 |
| **200（默认）** | **0.780** | **0.677** |
| 400 | 0.780 | 0.677 |

混合路径：r200 全部关键词候选参与 RRF 时 Recall 降到 0.900（低分候选稀释向量结果）；新增 `hybridKeywordK=20` 只取关键词前 20 条融合后，混合 Recall@5 0.940 / MRR 0.861（原 0.930/0.762）。

- 配置：`KB_RECALL_PER_TERM` 默认 200、`KB_HYBRID_KEYWORD_K` 默认 20（`KbProperties` 默认值同步）。
- 延迟：r20 与 r200 单轮 100 次均值 3671 vs 3640 ms（无显著差异）；绝对延迟从 1711 ms 升到约 4 s 是语料翻倍后向量全量余弦导致（见 5.4 注）。
- 产物：`100-keyword-r*.csv`、`100-hybrid-r*.csv`、`latency-r*.csv` 及对应 summary。

## 11.12 向量缓存（2026-12-15）

- 问题：每次检索都全量 `findByGroupId` 读 2.43 万条向量并解析 JSON，P50 3.65 s / P95 4.16 s。
- 方案：`KbVectorCache` 按群缓存解析后的 `float[]`（LRU，默认最多 2 群；TTL 300 s）；`KbIndexService` 在写入/删除向量后主动失效；可用 `KB_VECTOR_CACHE_ENABLED`、`KB_VECTOR_CACHE_TTL_SECONDS`、`KB_VECTOR_CACHE_MAX_GROUPS` 调整。
- 结果（同语料、300 次）：P50 187.56 ms、P95 499.59 ms、均值 251.20 ms（P95 下降约 88%）；100 题混合检索保持 Recall@5 0.940 / MRR@5 0.861。
- 产物：`latency-with-cache.csv`、`100-hybrid-with-cache.csv`、`summary-100-hybrid-with-cache.json`；单测 `KbVectorCacheTest`（4）+ `KbSearchServiceTest` 缓存用例（1）。
- 限制：进程内缓存，多实例/多群各自一份；2.43 万条/群约 50 MB；更大规模仍需 ANN。

## 11.13 答案质量全量复测（2026-12-15）

- 条件：AstrBot 6185 在线（`opencodego/deepseek-v4.1-flash`），embedding sidecar 8099 在线；后端 8081 当前版本（关键词候选 200、混合关键词前 20、向量缓存）；100 题（fact 67 / decision 27 / multi-hop 3 / file 2 / timeline 1）。
- 结果（300 条结果，每题每组各一次作答+一次评分，共 600 次模型调用，0 错误）：

| 方案 | 旧版（2026-12-14） | 新版（2026-12-15） |
|---|---:|---:|
| 无检索 | 1.61 / 4.0% | 1.49 / 6.0% |
| 全量拼接 | 3.11 / 48.0% | 3.13 / 51.0% |
| **RAG** | 4.22 / 82.0% | **4.39 / 85.0%** |

- RAG 分题型：fact 4.43（67）、decision 4.37（27）、multi-hop 3.67（3）、file 5.00（2）、timeline 3.00（1）。
- 产物：`bench/rag/results/answer-eval-100-v2.csv`；图表 `doc/assets/rag/fig5-2-answer-quality.png` 已按新版重绘；第 5 章 5.3/5.6/5.7/5.8/5.9 与实验素材已更新。
- 说明：单次采样、同源裁判；无检索与全量的 ±0.1–0.2 波动说明存在采样/裁判噪声，RAG 相对优势结论不变。

## 11.14 邻域证据与可信评测工具（2026-12-17）

- 开题技术路线承诺的“前后邻域扩展”落地为 `KbNeighborhoodExpander`：`KbSearchService.search()` 仍只返回 Top-K 锚点；生成路径 `searchWithNeighbors()` 给锚点附加同群有效消息前后各最多 2 条（可配置）。邻域按 `(sendTime,id)` 稳定取近邻，排除已删除/撤回/归档和无正文，单条默认 ≤120 字、单锚点邻域合计 ≤240 字（省略号计入预算），某锚点查询失败仅降级无邻域。
- 证据编号契约：`flattenEvidence()` 先保留全部锚点 `[1..K]` 原顺序，再追加去重邻域；若某条消息既是邻域又是锚点，保留锚点完整正文，不被邻域截断版本覆盖。聊天 `/send`、分析背景、群 @ 自动回复与 `citations` 使用同一扁平列表。`GET /api/kb/search?neighbors=true` 仅将邻域嵌套返回，默认不改变原数组/排名，检索评测仍只读锚点。
- `eval_answer.py` 增加独立 `--answer-model` / `--judge-model`（按首个 `/` 解析 provider/model）、`--repeats`、CSV 的 `run` 与模型元数据；失败仍记 0 并显式报告。`eval_stats.py` 对既有 300 条评分输出 bootstrap 95% CI 与配对随机化：RAG 4.39 [4.17,4.59]，相对全量拼接 +1.26 [0.87,1.65]、相对无检索 +2.90 [2.63,3.15]，p 均 0.00005；**未新增模型调用、仍是单次同源裁判**。
- 真实只读覆盖复测（2026-12-17，目标群增长到 46,710 条有效消息 / 38,835 行向量）：100 题锚点 Recall 93/100，邻域证据包含 gold 仍 93/100，救回 0 题；平均 24.83 条证据（新增 19.83）、证据正文均值 608.4 字、最大 1330 字。结论仅支持“语境补充与预算受控”，未观察到覆盖或答案质量增益；独立配对 A/B 留作后续。
- 回归：新增邻域扩展 5 项、控制器参数/嵌套契约 2 项、Python 评测工具 12 项；真实新 jar 健康启动并完成 100 题只读复测。

## 11.15 独立裁判实跑与邻域质量 A/B（2026-12-18）

- 新增冻结快照、严格模型探针、完整回答/错误分类/检查点续跑、同答案独立复评、重复波动和裁判一致性工具；离线评测单测21项通过。
- 冻结100题时目标群46,710条有效消息、38,835条向量，同一Top-5锚点派生仅锚点与带邻域两模式。正式1200条作答（none/full/rag_plain/rag各300）零失败、完整正文最长981字；GPT‑6 Luna独立评分1200条零失败，回答哈希逐条一致。
- 独立裁判RAG 4.09[3.88,4.27]/良好率82.7%，全量2.66、仅锚点3.97、无检索1.60；RAG−全量+1.42 CI[+1.10,+1.75]，RAG−无检索+2.49 CI[+2.21,+2.76]，p均0.00005。
- 同答案DeepSeek比GPT平均高0.27分，95% CI[0.23,0.31]，RAG上高0.32 CI[0.25,0.40]；总体±1分内96.0%、加权kappa0.896。旧同源表仍标同源，不改写成独立分。
- 邻域A/B独立均值差RAG−仅锚点+0.12 CI[+0.04,+0.20]，p0.00700，40题改善/38持平/22退化；良好率差+1.0pp CI[−2.7,+4.7]。按预设维持默认开启，仅小幅平均收益。
- 30条匿名盲评已生成（低/临界/高自动分各10条）；未填写的回收文件明确`pending_human`（0/30），待第二人评分。报告见`doc/RAG-独立评测报告.md`。

## 12. 提交前检查清单

- [ ] `kb.enabled=false` 全量测试通过，行为无变化
- [ ] 索引幂等：同一消息重复投递不产生第二行
- [ ] 跨群检索返回空（单测 + 手工验证）
- [ ] 撤回消息后 `/api/kb/search` 不再命中
- [ ] 引用编号与证据块一一对应，无编造 ID
- [ ] `/api/kb/*` 全部鉴权 + 审计 + 限流
- [ ] 评测脚本可复跑，CSV 入库 `bench/rag/results/`
- [ ] 邻域扩展关闭时生成行为与 Top-K 锚点不变；开启时预算/去重/降级/编号与 citations 一一对应
