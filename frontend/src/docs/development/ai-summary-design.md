---
title: AI 摘要实装方案
description: 现行按需摘要、批量补摘要、群日报、运行时配置、失败语义与限制
updated: 2026-12-17
---

## 实装范围

AI 摘要已实装为三条链路：单条按需摘要、管理员批量摘要、群日报生成与推送。早期设计稿中的分阶段计划和待补缺口已经落地，不再作为当前说明。消息入库不再自动投递摘要任务，避免活跃群持续把每条消息送给模型。现在只有以下动作会生成摘要：

- 登录用户在消息界面点击摘要，调用 `POST /api/messages/{id}/summarize`。
- 管理员在后台数据维护中发起批量任务，调用 `POST /api/messages/process`。
- 用户生成某群某日日报，定时任务按配置投递日报任务，或管理员/群成员通过同步、异步接口触发生成。
- 管理员手动把已生成日报推送到群，这只发送不调用模型。

结构化结果与日报分别落在消息字段和 `group_digest` 表。模型统一走 AstrBot，不直接由浏览器调用模型服务。摘要默认开启，但运行配置可以整体关闭；关闭后单条、批量、日报生成与读取日报都拒绝，已有数据不会删除。

## 消息摘要数据与解析

`messages` 表除原始 `ai_summary` 外，还有结构化展示字段：

| 字段 | 含义与写入 |
| --- | --- |
| `ai_summary` | 模型原始输出文本，成功回填时保存。 |
| `ai_tags` | 从 JSON `tags` 数组按非空值去空后用逗号连接，最长 255 字符。 |
| `ai_sentiment` | 从 JSON `sentiment` 取文本并去空白，最长 16 字符。 |
| `ai_summary_short` | 从 JSON `summary` 取短摘要，或纯文本回退内容，最长 500 字符。 |
| `ai_summarized_at` | 写入结构化结果时为空的记录补当前时间；已有时间不覆盖。 |
| `processed` | 摘要成功或确认空内容处理后置为 `true`，与是否已写结构化字段一起影响批量候选筛选。 |

`ai_model` 列存在于消息实体，但当前 `AiSummaryParser.applyStructured` 不写该字段，应以 AstrBot 调用日志确认本次模型，不能把该列当可靠模型审计。标签与情绪是模型输出的短文本，前端标签搜索依赖这些字段；标签没有固定词表，JSON 中也允许缺少部分键。

解析器先剥掉 Markdown 代码围栏，再用括号配平与字符串转义识别文本中最后一个完整顶层 JSON 对象，以抵抗模型在答案前后夹带工具调用 JSON。若解析到对象，按字段写入；缺少 `tags`、`sentiment` 或 `summary` 时对应字段保持原状或回退原文本。若找不到对象、不是合法 JSON，或内容根本不是 JSON，解析失败不抛异常：整段清理后的文本作为 `ai_summary_short`，消息仍算成功并置 `processed=true`。因此“摘要成功但标签、情绪为空或格式像普通段落”多数是模型未遵循结构化输出，不是 RabbitMQ 故障。原始输出仍保存在 `ai_summary`。

`AiSummaryParser.toView` 把结构化字段组装成前端视图，`tags` 为数组、另有 `summary`、`sentiment`；对只有原始文本的旧消息会尝试从旧输出补解析。`hasSummary` 判断原始摘要、短摘要、标签任一非空，用于避免重复生成。旧数据没有结构化列时，可能显示为从原文解析或需要重新生成。

## 触发路径与人、模型选择

### 单条按需

`POST /api/messages/{id}/summarize?force=false` 需要登录并拥有消息所在群访问权，管理员豁免群可见性。没有可用摘要时调用模型；已有摘要且 `force=false` 直接返回缓存，不计本次限流。强制重算 `force=true` 会重新调用模型并覆盖同一消息的展示字段。真实调用前每用户每分钟最多 10 次，超限返回 429。消息不存在返回 404，总开关关闭 403，渲染后没有可摘要文本返回 400，模型不可用或返回空返回 503。

摘要渲染由 `renderMessageForSummary` 生成消息文本；带图片的消息会把本地图片作为消息段一起送给 AstrBot 的视觉配置，避免模型只看到图片路径。辅助分析“提取、总结、待办”等使用 `summarizeMessageStructured`，传入群类型上下文。成功后写字段、置处理标记并广播消息更新，网页自动刷新。单条接口不先检查全站每日额度，但成功写入会更新 `ai_summarized_at`，会计入当天全站生成数，因此大量手动单条摘要可以让 `doneToday` 超过 `dailyLimit`。已有摘要的 `force=true` 一般保留旧的 `ai_summarized_at`，不按本次重算重复计当天次数。

### 批量补摘要

`POST /api/messages/process` 仅 ADMIN，`GET /api/messages/process/status`、`POST /api/messages/process/stop` 同样仅 ADMIN。投递前 `processLock` 保证同一时刻只有一个批量请求进入，另有任务进行中或队列有积压时返回 409。`groupId` 与 `start` 至少提供一个，防止无条件扫描全库。

请求字段与筛选语义：

- `groupId` 指定群；`start`、`end` 进一步按 `send_time` 过滤，日期格式可省时间。`end` 为纯日期时取当日结束。指定群必须通过群白名单检查，未指定群时逐条按白名单过滤。
- `limit` 是本次最多选中的消息数，默认 100，管理员上限 2000。该接口仅管理员可用，选择数量还会被 `dailyLimit - doneToday` 剩余额度截断，额度为 0 时返回 429。
- `minLength` 为正整数时覆盖运行时最短长度，否则用配置值；按 `content.trim().length()` 比较。`onlyText` 默认 `true`，只选消息类型为 `TEXT` 且正文不以 `[` 开头的消息，过滤媒体占位符与方括号包裹内容；显式传 `false` 可让其他类型进入候选，但仍受最短长度与 `processed=false` 限制。
- 候选集只由来处理过的未删除消息，不批内去重历史已处理记录。每条投递 `AiAnalysisPayload(messageId, content, requestedBy)`，`requestedBy` 是发起管理员用户 id，供消费者选人格。

返回 `status:"ok"`、`queued`、`skipped`、`estimatedTokens`、`estimatedMinutes`、`remainingQuota`。估算按每条 1500 token、8 秒粗算，只用于进度预期，不是计费或模型实际用量。操作记录审计动作 `AI_SUMMARY_BATCH`。`GET /process/status` 返回 `queueDepth`、`processing`、`batchSize`、`batchDone`、`doneToday`、`totalPending`、`running`、`config`。进度不能只看队列深度，因为消费者预取后消息会离开就绪计数；实现用今日完成数与投递时基数之差判断本批是否还在处理中。

`POST /process/stop` 清空 `ai.analysis.queue` 中尚未被消费的任务，返回 `status:"stopped"` 与 `purged`，保留 DLQ，并记录 `AI_SUMMARY_BATCH_STOP` 审计。它不能回收已被消费者预取、正在调用模型或正在重试的少量任务，也不能撤销已写摘要。停止后这些在途任务仍可能完成，停止页面后应观察已处理数与消息变化确认。队列技术细节见[消息队列指南](rabbitmq-guide)。

### 消费者执行与失败

`AiAnalysisConsumer` 用 AI 容器 prefetch 3，不加长数据库事务包住模型 HTTP 调用。消费时按 `messageId` 查最新记录，不存在或 `processed=true` 直接确认；渲染内容为空时把摘要清空并置 `processed=true` 后确认。否则按消息所属群解析 `groupType`，渲染文本与图片，按触发者 `requestedBy` 解析人格配置，带图时选视觉配置，再调用结构化摘要。成功后回写原始摘要、结构化字段、`processed=true`，保存并广播更新。

技术失败包括 AstrBot 不可用、超时、下游异常或返回空白，消费者抛运行时异常，RabbitMQ 总尝试 3 次后进 `ai.analysis.dlq`。DLQ 监听只写错误日志，不改消息，因此这类消息 `processed` 保持 `false`、摘要字段为空，修好模型后可重新被符合范围的批量任务选中。模型返回非 JSON 不属于技术失败，会按上文纯文本回退并标记已处理，不会自动重试。限流、额度与可选范围在投递时决定，已入队任务不受后续每日额度重新拦截；白名单与总开关在单条/日报接口检查，批量候选按投递时白名单过滤。

## 群日报

群日报按 `(group_id, digest_date)` 唯一。`GroupDigestService.generateDailyDigest` 先检查总开关与白名单，再查当天是否已有记录：已有且 `force=false` 直接返回旧日报，不调用模型；已有且 `force=true` 重用同一行覆盖。输入与模型调用如下：

- 候选只取指定日期整天内、归属群内、消息类型为 `TEXT` 且正文长度达到运行时 `minLength` 的消息，不直接用图片、语音或文件内容。每行按“昵称: 内容”拼接，单条截断 200 字符，本地媒体 URL 换成可读媒体占位。总输入超过 `maxInputChars`（默认 12000）时中间省略、保留两端，避免后段长群聊直接截掉全部末尾。
- 若 `kb.enabled` 与 `kb.digest-history` 都开启，会从当天已有标签和较长消息形成查询，最多检索同群 10 条并排除当天消息，只保留日期早于目标日的最多 3 条作为历史背景。历史片段只是附加提示，不替代当天消息，检索失败不影响日报生成。
- 调用 `astrBotService.chat(prompt, null, "group.digest", personaConfig)`，人格来自触发者用户 id；定时任务与系统调用没有用户上下文，用默认人格。标签任务为 `group.digest`。模型输出经 `applyModelOutput` 剥围栏后解析 `tags`、`sentiment`、`summary`，解析失败把纯文本作为摘要，不因格式错判为技术失败。解析结果写 `group_digest` 的摘要、标签、情绪、消息数与模型名等展示字段。
- 同步调用等模型返回后保存；并发写同群同日若撞唯一约束，会回读已有记录返回，不以报错打断已有结果。日报不使用批量摘要的 `dailyLimit` 与 RabbitMQ 摘要队列，只受总开关、白名单、最短长度、最大输入长度与模型可用性约束。

失败语义区分业务与技术：该群当天没有可摘要消息（400）、总开关关闭或群不在白名单（403）属于业务失败，同步接口返回对应错误；异步消费者遇到 `BizException` 只记日志并确认，不进 DLQ。模型不可用、超时、返回空或保存异常属于技术失败，同步返回 503，异步经总尝试 3 次后进 `group.digest.queue.dlq`，DLQ 只记日志，该群当天没有日报，修复后可手动重生成。`force=true` 仍是一次新模型调用，不能挽救上游不可用。

日报接口与页面的同步、异步、历史、推送数据流：

- `POST /api/groups/{groupId}/digest` 同步生成或读缓存；`POST /digest/async` 校验后投递 `{groupId,date,force,requestedBy}` 到独立队列 `group.digest.queue`，prefetch 为 1，串行处理避免多份大模型调用并发。前端得到 `queued` 后轮询 `/digest/latest` 或 `/digests`，不是立即拿到正文。
- `GET /digest/latest` 无日报时 `data=null`；`GET /digests?limit=` 返回历史列表，`limit` 1 至 200，用于日期切换与导出 Markdown。导出在浏览器用已取内容生成文件，不需要额外后端导出接口。
- `POST /api/groups/{groupId}/digest/push?date=` 仅 ADMIN，先校验当天已有日报，没有返回 400，不隐式生成。推送用 `buildPushText` 拼纯文本日报，经当前 `ImGateway.sendGroupMessage` 发到当前渠道的群，不专属 NapCat；失败返回 503，成功与失败写 `AI_SUMMARY_DIGEST_PUSH` 审计。返回的 `napcatMessageId` 是沿用的响应字段名，官方渠道下具体值以网关结果为准。推送不受摘要队列串行控制，与生成并发时可能推到旧版本或新版本，先确认最新内容再推。

## 定时日报与运行时配置

`GroupDigestScheduler` 用 `SchedulingConfigurer` 动态注册任务。cron 为空（默认）时不注册任何定时任务，应用正常启动；非法 cron 不会拖垮启动，日志记录错误并跳过。后台保存配置后发布 `SettingsChangedEvent`，调度器取消旧任务再按新 cron 注册，无需重启。到点执行时若总开关关闭直接跳过；目标群来自 `digestGroups`，为空则取当天有消息的群；逐个跳过白名单外和当天已有日报的群，其余投递队列，操作人固定审计为 `system`。定时任务只生成，不自动推送到群，也不调 `force=true`。多实例部署时每个实例都可能按同一 cron 注册并投递，当前没有分布式调度锁，应只让一个实例启用定时任务或外部避免重复；重复投递由已有日报缓存与唯一键兜底减少重复调用，但并发窗口仍需注意。

管理员通过 `GET/PUT /api/admin/ai-summary/config` 读写以下字段，PUT 支持只提交部分键，更新写审计并保存到相对 `backend/` 的 `data/application-override.properties`，同时更新内存值，摘要、日报和调度器立即使用新值：

| 字段 | 默认与范围 | 作用 |
| --- | --- | --- |
| `enabled` | `true` | 总开关。关闭后摘要/日报接口 403，定时跳过。 |
| `dailyLimit` | `300`，代码收敛 0 至 100000；`0` 表示不限 | 批量投递检查当天已完成摘要数，截断本次可选数量。完成数按 `ai_summarized_at` 当天统计，包含单条成功与批量成功。 |
| `minLength` | `8`，收敛 1 至 200 | 批量候选正文最小长度，也用于日报取数。 |
| `maxInputChars` | `12000`，收敛 1000 至 200000 | 日报拼接输入总长上限，超出做两端保留。 |
| `groupWhitelist` | 空，逗号分隔群号 | 空表示不限群；非空时只有名单内群可被批量选择、生成或读取日报。 |
| `digestCron` | 空 | Spring 六段 cron，含秒；空关闭定时，保存非法值返回 400。 |
| `digestGroups` | 空，逗号分隔群号 | 运行定时任务的目标群；空表示当天有消息的群，仍会过白名单。 |

后台配置页可以修改这些字段，组件控制页的摘要概览读取当前值。摘要总开关不控制知识库或普通聊天；`ai.reply.*` 是群自动回复配置，与摘要总开关独立。模型选择涉及 AstrBot 的 `astrbot.summary-model`、人格档案与视觉配置：单条用当前登录者人格，批量用发起批量者人格，日报用触发者人格；带图摘要走视觉路径，所选摘要模型不存在或未启用时回退档案默认，摘要模型不支持图片时保留视觉档案模型。排查“配了模型却走了别家”先看 AstrBot 调用日志与实际配置档案，不只看摘要设置页。

## 查询、标签与限制

- 标签/关键词搜索 `GET /api/messages/search?groupId=&tag=&keyword=&limit=50` 依赖已生成摘要的 `ai_tags` 与短摘要。标签无命中时前端可退化为关键词并提示原因，后端仍要求 tag 或 keyword 至少一项并校验群可见性。未做摘要的消息没有标签可搜，仍可按正文关键词搜索。标签是模型自由生成，不做同义词归一，质量取决于输出与重新生成策略。
- 每日额度按消息条数，不按 token 计费；`estimatedTokens` 是固定估算。模型上下文长度、每次调用实际费用与上游账号额度由 AstrBot 及其提供商约束，本项目不保证模型费用上限。
- 摘要为按需与最终一致：入库后不会自动出现摘要；批量投递后要等队列消费和消息广播，停止可能仍在途；失败进入 DLQ 的消息需要修复模型后重投，不会在 DLQ 自动生成摘要。
- 结构化输出不允许自由 HTML 或脚本；前端只按标签、文本和情绪展示。模型仍可能生成错误标签或摘要，搜索与日报只是辅助信息，不应当作事实校验。模型提示可能受消息原文注入影响，限制机器人权限并审查上游模型行为。
- 迁移或排查用到的表与队列：消息字段在 `messages`，日报在 `group_digest`，摘要队列与 DLQ 见[消息队列指南](rabbitmq-guide)，接口参数与权限速查见[API 接口文档](api-reference)，页面操作与主动推理故障见[排障手册索引](troubleshooting-playbook)。
