---
title: 知识库（RAG）接入方案
description: 本地 Embedding sidecar、消息索引、混合召回与降级、接入路径和当前限制
updated: 2026-12-21
---

## 当前实现范围

群聊 RAG 已从早期云端嵌入设计稿演进为本地实装：后端调用本地 Python Embedding sidecar，把保存的群消息切片、向量化并写入 MySQL 的 `message_embedding`，同时通过 Outbox 同步到 Qdrant。当前部署环境默认由 Qdrant 做过滤 ANN 召回，再与会话内关键词结果做 RRF；MySQL 向量扫描仍保留为配置回退。早期设计中的云端嵌入服务、独立 `RerankClient`、`/api/kb/ask` 仍不是现行运行方式。当前没有启用的重排阶段，RRF 融合后直接取 Top-K。

已接入的检索入口有五类：网页 AI 对话勾选“引用群历史”、群聊与私聊的 AI 自动回复提示词、六维分析附带历史背景、群日报附带历史片段，以及管理员直接调用检索接口。单条 AI 摘要、批量摘要与群日报正文本身并不从知识库生成，日报只是在生成时可选附带检索到的更早历史。各入口在对应文档展开，接口格式见[API 接口文档](api-reference)。

## 组件与数据

- `embedding/server.py` 是基于 FastAPI 的 sidecar，只监听 `127.0.0.1:8099`，提供 `GET /health` 与 OpenAI 兼容的 `POST /v1/embeddings`。模型是本地 `BAAI/bge-small-zh-v1.5`，默认 512 维、CPU、最大序列长度 512，返回归一化向量。模型文件在 `embedding/models/bge-small-zh-v1.5`，不入仓库，由下载脚本获取。
- `/health` 在首次向量请求前返回 `status:"not_loaded"`，只说明进程与 HTTP 就绪，不加载模型；第一次 `/v1/embeddings` 才懒加载。模型目录缺失或不完整时，生成接口返回 503。返回 `ok` 后仍要看 `dim` 是否与后端期待一致。
- 后端客户端 `KbEmbeddingClient` 向 `kb.embedding.base-url` 加 `/embeddings` 发请求，每批最多 32 条文本，校验返回条数与每条维度等于 `kb.embedding.dim`。连接超时取 `timeout-ms` 与 2000ms 的较小值，读超时取 `timeout-ms` 与 500ms 的较大值，默认总超时 3000ms。它不负责加载模型，也不是云端 API 客户端。
- 表 `message_embedding` 每行保存 `message_id`、`group_id`、`chunk_index`、`chunk_text`、JSON 文本形式的 `vector`、`model`、`dim`、`content_hash`、`created_at`。唯一约束是 `(message_id, chunk_index)`，按 `group_id` 与 `message_id` 建索引。一条长消息可以有多片，不是每条消息只存一个向量。

运行配置集中在 `application.yml` 的 `kb.*`：

| 配置 | 默认 | 作用 |
| --- | --- | --- |
| `kb.enabled` | `true` | 总开关。关闭后检索返回空、索引任务业务跳过、对话按无检索处理，消息主链不受影响。 |
| `kb.digest-history`、`kb.analysis-history` | 均为 `true` | 分别控制群日报与分析是否附带检索历史；都仍受总开关约束。 |
| `kb.embedding.base-url`、`model`、`dim`、`timeout-ms` | `http://127.0.0.1:8099/v1`、`BAAI/bge-small-zh-v1.5`、`512`、`3000` | 对应环境变量 `KB_EMBEDDING_BASE_URL`、`KB_EMBEDDING_MODEL`、`KB_EMBEDDING_DIM`。换模型或维度要同步重建向量。 |
| `kb.embedding.local-path` | 项目内模型目录 | 供配置与组件路径对齐，实际 sidecar 读取自己的 `KB_MODEL_PATH`。 |
| `kb.retrieval.final-k`、`max-chars` | `5`、`300` | 默认最终注入片段数与单片截断字符数；网页对话显式传 `topK` 可覆盖。 |
| `kb.retrieval.max-terms`、`recall-per-term` | `5`、`200` | 查询最多拆出的词与关键词路径每词召回上限。 |
| `kb.retrieval.recall-k`、`hybrid-keyword-k` | `20`、`20` | 向量侧取前多少条，以及混合融合时关键词侧取前多少条参与 RRF。 |
| `kb.retrieval.min-score` | `0.8` | 只用于纯关键词降级路径的最低得分。向量阈值与混合路径另算，见下文。 |
| `kb.retrieval.vector-cache-*` | 启用、TTL 300 秒、最多 2 群 | 进程内按群缓存解析后的向量，减少每轮重复读表与 JSON 解析。 |
| `kb.sync.*` | 启用、5 秒中继、120 秒处理租约、最大 300 秒退避 | 持久化向量同步任务的中继与重试；任务状态存 V9 `kb_vector_sync`。 |
| `kb.qdrant.*` | 仓库默认关闭/MySQL；部署可设 `mysql`、`shadow`、`qdrant` | Qdrant 地址、Collection、API Key、模型版本和查询超时。Qdrant 错误时自动降级关键词。 |

## 写入、切片与索引

新消息保存成功后，`MessageService.saveMessage` 在数据库保存与广播之后、若 `kb.enabled=true` 就向 `kb.index.queue` 投递 `{messageId}`。投递或向量服务失败不回滚消息，用户仍能在网页看到消息，稍后由补索引或队列重试处理。入库不再自动投摘要，但自动索引条件只依赖知识库开关与保存链路。

`KbIndexService.indexMessage` 按主键取消息的最新状态：

1. 消息不存在、已删除、已撤回或已归档：调用向量删除并清理缓存，返回跳过。对应的删除、撤回、归档链路也会做删除向量，避免旧向量被检索命中。
2. 只索引消息类型为 `TEXT`、`AT`、`REPLY`、`APP` 的文本。图片、视频、语音、文件、合并转发等类型会删掉已有向量并跳过，OCR 或语音转写不在索引范围。
3. `KbChunker` 清理 CQ 码，删除“图片已过期”“视频已过期”“媒体已过期”“语音转码失败”等占位，压缩连续空白；纯图片或上传路径、纯 URL 返回空串，清理后不足 2 字符不建索引。
4. 文本按 512 字符切片、相邻重叠 64 字符，一条消息最多 8 片。对片文本计算 SHA-256；若已有片数与哈希逐一相同则跳过重算，否则调用 Embedding 并在一个事务中先删旧片再写新片，提交后清除该群向量缓存。
5. 向量调用或维度校验等技术失败抛异常，交给队列重试与死信流程；业务跳过直接确认。失败不会写半份新向量，旧片在真正重写时删除。

管理员按群补索引调用 `POST /api/kb/reindex?groupId=&start=&end=&limit=1000`，服务查询该群有效消息并批量投递队列，`limit` 收敛到 1 至 5000，返回的是投递条数。它不等待嵌入完成，也不直接改表。已在向量表中的相同内容由哈希跳过，所以重复点击补索引通常不会重复计费，但会产生队列任务。后台组件控制页的知识库卡片提供按群补索引表单，单次输入范围 1 至 5000。

## 检索与融合

`KbSearchService.search(groupId, query, topK)` 强制要求 `groupId` 与 `query` 非空。检索词由 `KbQueryTerms` 从问题抽取，最多 `maxTerms=5` 个；关键词候选调用既有消息搜索限定同一 `groupId`，每词最多取 `recallPerTerm` 条并按消息合并。关键词路径统计命中词次数、正文全问题包含、摘要短文本命中和时间衰减等因素；纯关键词降级时会丢弃低于 `min-score` 的候选。关键词搜索还会命中消息摘要短文本，所以摘要标签与短摘要的质量会影响关键词召回。

向量侧先用同一个本地 Embedding 服务嵌入问题，再进入 `KbVectorStore`。Qdrant 模式下直接按 `group_id + self_qq + model_version` 过滤并取 `recall-k` 条；MySQL 回退模式下才读取该群 `message_embedding`、解析 JSON 并在应用内逐条计算余弦。相似度达到代码内阈值 `0.3` 的候选保留；阈值是向量侧常量，不是配置里的 `min-score`。`shadow` 模式会双查两套实现并记录 Top-K 重合，但返回 MySQL 结果，供切换验收使用。

最终分支：

- **无有效向量命中**：例如总开关之外 sidecar 不可用、超时、维度不符、该群还没有向量，或所有候选都低于相似度阈值。此时退化为纯关键词排序，按 `min-score` 过滤后取 `finalK` 条。对话主链不因向量故障报错，但召回质量、命中数会比混合路径低。
- **有向量命中**：对关键词排序前 `hybrid-keyword-k` 条与向量命中的各有序列表做 RRF，常数 60，同一消息两路命中则分数相加。按融合分从高到低取 `finalK`，并过滤已删除、撤回、归档消息。混合路径没有再用 `min-score` 硬截断，向量阈值 `0.3` 已在候选阶段生效。
- 最终片段内容取向量片文本或清理后的消息正文，超过 `max-chars` 截断。返回项的 `score` 在纯关键词路径是关键词得分，在混合路径是 RRF 值，不能直接互相比大小，也不代表校准概率。

检索结果仍会用消息主键查库并过滤归档、撤回、删除状态，因此索引稍有延迟时网页关键词也可能搜到刚入库但尚未生成向量的消息。向量路径要等索引队列消费完成才命中新消息。

## 证据块与各接入路径

`KbContextBuilder` 将片段拼入本轮模型输入：标题“群历史相关片段”注明仅本轮有效，逐条编号并附时间、发言人、内容，随后是“本次问题”和回答要求。要求只依据片段回答，不足时明确说群记录没有相关内容，引用时标注 `[n]`，不要编造消息 ID、时间、发言人。编号是给模型的引用标记，前端 `citations` 另带真实 `messageId`、`sendTime`、`sender`、`content`，用于点击回到原消息。模型不保证每次都正确引用，前端应把引用当补充定位，而不是把回答当事实核验。

| 入口 | 触发条件与参数 | 结果与边界 |
| --- | --- | --- |
| 网页 AI 对话 | `/api/astrbot/send` 的 `useKb` 为真，知识库开启且提供 `groupId`。默认 `topK` 用 `finalK`。 | 使用 `KbContextBuilder` 证据块，命中片段时响应增加 `citations`；用户原问题存入会话历史，证据块只进本轮模型输入，避免永久写进历史。默认开关关闭。勾选“引用群历史”可点击引用定位到群聊原消息，当前加载范围外只提示，不保证自动翻页到原消息。 |
| 群聊 AI 自动回复 | 自动回复流程触发，群聊构建提示词时以用户本条内容为查询，取 5 条。 | 片段作为“群历史相关片段”背景拼接，受 `kb.enabled` 控制，没有单列 `useKb` 请求开关；检索异常只忽略背景，不阻断回复。引用提示语气较软，不以每句强制编号作为现实保证。 |
| 私聊 AI 自动回复 | 私聊自动回复构建提示词，使用该私聊会话键检索，取 5 条。 | 与群聊使用同一服务但提示词称“最近的对话片段”，要求不要声称来自群聊。检索仍限定该会话键，不跨群检索。 |
| 六维分析 | `POST /api/astrbot/analyze` 与 `/analyze-selected`，`kb.enabled` 与 `kb.analysis-history` 都开启，带群号与分析文本。 | 用分析类型加材料前 300 字组查询，检索最多 3 条，追加在分析提示词末尾作为背景，明确可能与当前材料重叠且不改变 JSON 格式要求。失败按无背景继续。 |
| 群日报 | `GroupDigestService.generateDailyDigest`，`kb.enabled` 与 `kb.digest-history` 都开启。 | 用当天优先的 aiTags 与较长正文拼查询，先取最多 10 条，再排除当天消息、只保留早于日报日期的片段，最多取 3 条附在日报提示词。日报正文仍由当天消息生成，不是知识库回答；失败不阻断日报。 |
| 管理员检索、补索引与向量巡检 | `GET /api/kb/search`、`GET /api/kb/status`、`POST /api/kb/reindex`、`GET /api/kb/vector-health`、`POST /api/kb/vector-cleanup`。 | 检索与状态需登录，管理员跳过群可见性；非管理员要求已绑定 QQ 且有该群访问权。补索引、健康巡检和失效向量清理仅管理员。 |

单条按需摘要、批量 AI 摘要与摘要设置不使用 RAG 证据块；它们的标签与短摘要会成为关键词检索可用的信号，但生成摘要时不会先查知识库。

## 权限、隔离与隐私

- 所有向量查询、关键词消息查询和缓存键都带 `groupId`，同一进程里不同群、不同会话键的片段不会混入彼此提示词。管理员通过接口指定群号补索引或查询，也不会把多群片段自动拼进一个对话。
- `/api/kb/search` 与消息搜索一致检查登录、QQ 绑定与群可见性；未绑定或无权返回 403。前端只展示服务端返回的片段与引用，不负责权限过滤。
- 嵌入推理只发生在本机回环的 sidecar，向量与原文切片存本机 MySQL，不调用云端 Embedding 服务。命中片段会拼入发往 AstrBot 及其上游模型的提示词，因此隐私边界还包括所选对话模型与服务商；本地嵌入不意味着整条回答链路完全离线。
- 群聊原文属于群内成员。管理员应限制 MySQL 备份、日志、Embedding、Qdrant 与模型目录访问，不把 8099 或 6333/6334 暴露公网。隐私移除请求需要同时处理消息与向量，正常删除、撤回与归档链路已同时传播到 MySQL 和 Qdrant，直接改库或绕过服务删除要另行清理两套索引。

## 状态显示与限制

管理员后台“组件控制”页的知识库卡片每 30 秒刷新 `GET /api/kb/status`，显示启用状态、模型名与维度、总切片数或按群补索引入口。接口固定返回 `mode:"hybrid"`、`vector:true` 与 `finalK` 作为预期模式描述，不主动探测 sidecar。前端结合 `embedding` 组件的运行态显示：组件未运行时提示“关键词兜底 · 向量服务未运行”；组件运行时若固定描述未变，显示“混合召回 · 向量 + 关键词”。因此该标签反映配置与组件探活，不是对每次向量请求成功的证明。组件显示运行中但 `/health` 仍是 `not_loaded` 时，第一次向量请求会触发模型加载，若模型缺失则失败并降级关键词。

排查时依次看 `embedding` 组件 `lastError`、`http://127.0.0.1:8099/health` 的 `status`/`dim`/`error`、后端 `KbSearchService` 与 `KbIndexService` 的告警、`kb.index.queue` 与 `kb.index.dlq` 积压，以及管理员知识库状态中的 `eligible`/`pending`/`chunks`。`status` 长时间停在 `not_loaded` 且没有首次成功请求是懒加载的正常表现；只有实际请求失败或 `error` 非空才说明模型加载异常。

管理员还可用 `GET /api/kb/vector-health` 查看失效向量、模型/维度不一致和容量 Top 10，并用 `POST /api/kb/vector-cleanup` 手动触发分批清理。后台定时巡检默认每 6 小时运行一次；它只删除消息事实源已经缺失、删除、撤回或归档的切片。

当前边界：

- 没有交叉编码重排或独立重排模型，混合路径是关键词与向量排名的 RRF。当前部署默认由 Qdrant 提供过滤 ANN，MySQL 路径保留用于回退和影子对比；MySQL 冷查询仍会受单群切片量、内存和 JSON 解析影响，Qdrant 本身依赖本机容器与持久化命名卷。
- 只有本地文本索引，不含图片 OCR、音视频转写、跨群检索、私聊与群聊互查或全网搜索。归档、删除、撤回消息不会进入证据块。
- 索引是最终一致：新消息先入库再异步生成向量，立即提问可能只有关键词结果；补索引只投递任务，排队或 Embedding 故障期间 `pending` 未清空是预期。队列失败与内容变化后要修复 sidecar 并重新补索引，而不是只改消息正文期待旧向量自动更新。
- 向量模型或维度改动必须同步重建该模型的全部切片。模型配置中的 `model` 只是请求标签，sidecar 实际加载哪个目录由 `KB_MODEL_PATH`/组件环境决定，两边不一致或维度不匹配会导致索引技术失败与检索降级。
- 重复消息清理或手工改库可能留下孤立向量。查询会过滤已删除、撤回、归档消息，定时巡检会清理 MySQL 和 Qdrant 中可识别的失效切片；必要时按群重新补索引并核验 `chunks`，不要直接清空任一侧索引后期望另一端自动重建。
- 降级关键词后仍然“能问答”，因此 RAG 故障不会以对话 500 的形式明显暴露。验收时要看检索模式、命中的 `messageId`、日志中的降级原因和 sidecar 模型状态，不以模型回答顺畅推断向量链路正常。

Qdrant 接入、分阶段迁移、同步 Outbox、查询切换和旧向量列退役见[向量数据库管理与迁移计划](vector-database-management-plan)。
