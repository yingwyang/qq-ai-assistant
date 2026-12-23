# QQ AI Assistant 本机验收记录

2026-12-23 · Windows · [1.0 终版范围与发布条件](FINAL-SCOPE.md)

**结论**　当前 Web 版可以继续联调。模型配置保存、无效回复拦截、接收账号隔离、引用原文和无证据处理已有自动回归。新包已在本机启动。真实 QQ 收发、完整问答对照和人工核验仍列为发布前工作。

## 这次解决了什么

| 现象 | 处理结果 | 核验依据 |
| --- | --- | --- |
| 供应商额度或鉴权错误出现在摘要、速览中 | 识别上游诊断、空回复和只有警告的内容。历史失败记录显示重试提示，空白或无效日报前后端均禁止推送。没有批量改写旧消息。 | `AstrBotChatAdapterTest`、`FallbackChatProviderTest`、`GroupDigestServiceTest`、浏览器回归 |
| 模型失败可能影响计费 | 模型返回空内容或抛错时释放预授权，禁止保存为正常助手回复。兼容接口按配置超时，区分额度不足与超时。默认保留全局备用模型关闭。 | `AstrBotReservationOrderTest`、`OpenAiCompatChatProviderTest` |
| 前端保存是否可靠 | 保存后由后端持久化账号配置。重启后核对到加密的提供商列表和模型密钥字段，模拟保存失败与切换账号时页面不会把旧密钥带入新账号。 | `ProviderSettingsPersistenceTest`、`UserSettingsServiceTest`、浏览器和本机数据库检查 |
| 同一群切接收账号时看到旧结果 | 消息分页、增量、成员、WebSocket 广播带账号范围。浏览器丢弃过期的昵称、摘要和日报结果，忽略其他账号的撤回事件。组件卸载后不再由旧连接触发重连。 | `MessageControllerPagedOffsetTest`、`FrontendMessageWebSocketBroadcastTest`、[浏览器夹具](../frontend/scripts/verify-chat-scope.js) |
| 勾选引用后检索为空仍产生普通回答 | 文字与带图提问都传递 `useKb`。关闭、空结果和检索异常分别提示，均在建会话、冻结积分和调用生成模型前结束。向量检索不可用时仍允许关键词命中。 | `AstrBotEvidenceTest`、[接口约定](../frontend/src/docs/development/api-reference.md) |
| 老引用需要手动翻页 | 点击编号请求原文，按当前群、接收账号、消息主键和可见状态验证。展开显示正文、发送时间及发送人，已加载的原消息同步定位。撤回后重新点开不可读。 | `KbControllerNeighborhoodTest`、`KbSearchServiceTest`、[引用组件](../frontend/src/components/KbCitations.vue) |
| 旧评测工具缺少账号 | 五个实时检索入口传递 `selfQq`。参考文本和当日拼接基线按同群同账号取数并过滤撤回、删除、归档。 | [评测说明](../bench/rag/README.md)、`test_eval_scope.py`、只读 SQL 核验 |

### 配置与实际调用

前端输入后需要点保存，关闭页面前留意保存与同步的结果。个人提供商和账号模型密钥写入后端时加密。AstrBot 自己维护另一份运行配置，二者的存储和计费含义不同。现有千问测试密钥在 AstrBot 上游配置中，不能凭模型名称认定为个人自带密钥或免平台积分。无需为了保存设置改为桌面客户端。

通过本机 AstrBot 验证 `qianwen/qwen3.6-flash` 处于启用状态。独立会话返回 OK，另一次用虚构的图书馆会议通知生成 JSON，摘要含正确地点，标签为非空数组，情感为 neutral。没有发送真实群聊原文给生成模型，也没有向真实 QQ 群或私聊发消息。测试密钥应在结束使用后撤销或轮换。

## 测试与部署结果

| 检查 | 本轮实测 |
| --- | --- |
| 后端 | 163 个测试类，823 项中 822 项通过、0 失败、0 错误、1 项跳过。隔离 Redis 实例的真实序列与过期测试通过，实例已关闭。唯一跳过的 `QwenSummaryProbeTest` 要求专用环境变量，千问实调走 AstrBot。 |
| 前端 | `guard`、`test:official`、`build`、`budget` 均通过。入口 56,546 字节，预算 60,000 字节。浏览器使用本地夹具，包括旧响应晚到、无效推送、旧原文、撤回与带图分支。 |
| 评测工具 | 33 项 Python 测试通过。100 题共 108 次引用、103 个不同消息主键，103 条均在库、已索引且属于同一群同一接收账号。对照组 SQL 已用实际数据只读核验。 |
| 启动与代理 | 前端 5173、后端 8081、AstrBot 6185、Embedding 8099、Qdrant 6333 返回 HTTP 200。后端及前端代理的健康接口均返回 ok 和请求标识。未登录请求引用接口返回 401，无正文。 |
| 存量与索引 | 本机 Flyway 9.2，消息 263,279 条，MySQL 向量行与 Qdrant 精确点数均为 210,793。同步表当时仅见 INDEXED 与 DELETED。数量相等不能证明每条内容相同，保留 MySQL 向量列。 |

最终后端包为 `backend/target/qq-ai-assistant-1.0-SNAPSHOT.jar`，SHA-256 为 `88d6d183cb4fc9029f080aa33f3b7a7772df734a9353bd98841a38cc06cf6c07`。使用默认 JVM 参数完成全量回归后单独打包。中途一次尝试加速的运行因 JVM 代码缓存耗尽而失败，已撤销临时参数并完整重跑。

截至 14 时 53 分，新包运行日志有 0 条 ERROR、7 条 WARN。其中两条来自主动验证未登录访问的 401，其余涉及 Flyway 对本机 MySQL 9.5 的版本提示、Hibernate 方言、Open Session in View 和首次请求的映射缓存。封版部署时需在指定的 MySQL 版本上验证迁移与恢复。

## 检索专项核验

本机评测群在指定接收账号下有 52,165 条可见消息，MySQL 对应的向量片与 Qdrant 按群、接收账号、模型版本过滤后的点数均为 46,525。测试仅调用回环地址的向量化与向量查询服务，全程不请求外部生成模型。

| 100 题本地向量单路检查 | 结果 |
| --- | --- |
| 方法 | 每题单独生成 512 维向量，分数阈值 0.3，每题最多取 20 个点，按消息主键去重，命中任一参考消息即计一次 |
| 命中题数 | 前 5 条 94/100，前 20 条 97/100 |
| 范围核对 | 2,000 个候选点中群、账号、模型版本不匹配 0 个。去重后 1,793 条消息，在 MySQL 中仍可见 1,793 条 |
| 本次向量化加查询耗时 | 平均 47.9 ms，P50 35.2 ms，P95 73.1 ms。预热后串行测量，排除关键词、融合、邻域、权限、生成和页面渲染耗时 |

**指标边界**　本轮没有可用于登录态批量评测的令牌，未跑完整的 `/api/kb/search` 混合检索，也未重新生成全部回答。2026-12-18 的[独立裁判实验](RAG-独立评测报告.md)使用当时的模型和快照，100 题 × 4 组 × 3 次，共 1,200 个回答。无检索、当日拼接、仅锚点、锚点加邻域分别为 1.60、2.66、3.97、4.09 分。这些分数没有衡量当前千问模型的忠实度。人工盲评状态为 0/30。

## 复查与下一次验收

在仓库根目录运行基础回归。真实 Redis 测试另行使用隔离实例，设置 Maven 属性 `qqai.redis.live=true` 和 `qqai.redis.test.port`。日常默认运行会跳过 Redis 与千问直连探针。

```powershell
Push-Location backend
mvn.cmd -B test
Pop-Location
Push-Location frontend
npm.cmd run guard
npm.cmd run test:official
npm.cmd run build
npm.cmd run budget
Pop-Location
py -3.13 -m unittest discover -s bench/rag -p 'test_*.py'
py -3.13 bench/rag/validate.py
```

下次按[终版演示流程](FINAL-SCOPE.md)验证真实双账号收群事件、同一消息的去重与可见性、撤回和权限收回。现有数据库按群和平台消息 ID 去重，浏览器模拟两份记录通过不等于双接收端已实测。另需复核多媒体、断线恢复、完整问答指标、人工盲评及隔离部署恢复。没有验证的项目保留为待验收。
