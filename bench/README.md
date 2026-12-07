# bench —— 可重复性能基线

一条命令跑「真实 UI 会话」，输出耗时中位数、内存峰值、关键计数。只读接口，不写库，不改业务代码，
只依赖 Python 标准库（HTTP 用 `http.client`，内存用 `psapi`/`/proc`，DB 计数用本机 `mysql` CLI）。

## 为什么选这条入口

前端真实请求顺序就是这条链（`frontend/src/services/api.js`）：

1. `GET /api/messages/recent-groups` —— 进首页侧边栏必发
2. `GET /api/messages/group/{g}/paged?page=0&size=50` —— 点开群的首屏
3. `GET /api/messages/group/{g}/before?beforeRecvMs=&beforeId=&size=50` —— 上滑翻页（keyset），每滑一屏一次

这条链覆盖了最重的读路径：群权限校验 → 消息分页查询 → 逐条实体化 + `serverRecvMs` 补齐
→ reactions / aiSummary 组装 → 整包 JSON 序列化。压测价值高于任何单个接口。

## 命令

```bash
# 默认：3 轮 × 20 会话 × (首屏 + 4 次翻页)
python bench/baseline.py

# 换规模 / 换群 / 落盘
python bench/baseline.py --sessions 30 --pages 8 --runs 5 --json-out bench/last.json

# 后端不在 8081
python bench/baseline.py --base-url http://127.0.0.1:8081
```

前置条件：

- 后端已起（`java -jar target/qq-ai-assistant-1.0-SNAPSHOT.jar`），读 `backend/.env` 里的
  `JWT_SECRET` 自签 token，默认身份 `uid=2 / xx / ADMIN / tv=6`（`users.token_version` 必须对得上，
  改过密码就要跟着改 `--tv`）。
- 默认群 `1121567934`（3256 条）；群内消息少于 `(pages+1)*size` 时最后几页会空，脚本会提前停。
- `mysql` 在 PATH 上才能读 DB 计数；没有就自动跳过，其余照常。

## 输出怎么读

```
[bench] run 1: 2.943s | 请求 120 (200:120 其他:0) | 消息 5000 | 峰值RSS 578.8MB
        DBΔ Com_select=901 Handler_read_next=414860 ... Questions=1404
...
总耗时   中位数 2.371s   (min 2.142 / max 2.943, n=3)
内存峰值 采样 592.8MB
计数     360 请求 / 15000 消息 / 200:360 其他:0
分端点   recent-groups p50=73.4ms p95=103.5ms | paged p50=8.2ms p95=14.9ms | before p50=8.0ms p95=14.9ms
BASELINE_JSON {...}
```

| 字段 | 含义 | 不能当成什么 |
| --- | --- | --- |
| 总耗时 | 一个会话（6 请求）串行跑完的墙钟，含保留的 TCP/HTTP 长连接复用 | 不是并发吞吐；没有 QPS 概念 |
| 中位数 | 3 轮里取中位，抑制 JIT/连接池预热导致的漂移（run 1 通常最慢） | 不是 p50 延迟；那是下面分端点 |
| 峰值 RSS | 后端进程工作集每 100ms 采样最大值（Windows `WorkingSetSize`，Linux `VmRSS`） | 不是 JVM 堆；含 metaspace/直接内存/代码段 |
| 计数 | 请求数、HTTP 200 数、消息行数 —— 用来核对负载没缩水 | 非 200 会直接打印并计入 `http_bad`，不为 0 时基线作废 |
| DBΔ | 每轮 20 会话造成的 `SHOW GLOBAL STATUS` 增量：`Questions`（服务端语句数）、`Innodb_rows_read`、`Handler_read_next`、buffer pool 读请求 | MySQL 全局值，同机其他连接的活动也会混进来；只宜看量级与前后对比 |
| 分端点 p50/p95 | 单个 HTTP 请求「发出 → 读完响应体」的客户端耗时 | 不含浏览器渲染/解析 JSON 的时间 |

## 当前基线（2026-12-08 00:12，commit `1e24a16`，本机）

| 项 | 值 |
| --- | --- |
| 总耗时（20 会话 / 120 请求） | **中位 2.371s**（min 2.142 / max 2.943） |
| 内存峰值（后端进程 RSS） | **592.8 MB** |
| 每轮消息数 / 请求数 | 5000 / 120，全部 200 |
| recent-groups | p50 73.4ms / p95 103.5ms |
| paged（首屏 50 条） | p50 8.2ms / p95 14.8ms |
| before（翻页 50 条） | p50 8.0ms / p95 14.9ms |
| DBΔ / 20 会话 | Questions 1404、Innodb_rows_read 424700、Handler_read_next 414860 |

折算：单会话 ≈ 118ms；单请求 ≈ 19.8ms；**每请求约 11.7 条 SQL、3539 行 InnoDB 读**，
翻页稳定在 8ms 量级，主要成本在 `recent-groups`（73ms）和序列化。

## 边界（比较前必读）

- 本机回环、单进程串行：**不是**生产并发模型，不能换算 QPS。
- 数据量固定（20706 条消息、最大群 3256 条）；数据涨一个量级需要重测。
- 后端按默认配置运行（`archive.cold.enabled=false`），冷热分离不参与本基线。
- 同一台机器上跑两遍才有意义；换机器/换 MySQL 版本/换 JVM 参数后数字不可比。

## A/B：群列表快照（2026-12-08 起）

`recent-groups` 已改成读预聚合快照（`messages.recent-groups.snapshot-enabled`，默认 true），
最后消息时间/未读最多滞后 `refresh-ms`（默认 5000）。做前后对比时**只切这一个开关**，别同时改别的：

```bash
# 开（默认）
java -jar backend/target/qq-ai-assistant-1.0-SNAPSHOT.jar
python bench/baseline.py --runs 3 --sessions 20 --pages 4

# 关（回到实时聚合）
java -jar backend/target/qq-ai-assistant-1.0-SNAPSHOT.jar --messages.recent-groups.snapshot-enabled=false
python bench/baseline.py --runs 3 --sessions 20 --pages 4
```

实测（同一时段、同一脚本、热机后各 3 轮）：开 0.715s（0.710–0.807）／关 1.966s（1.933–1.983），
`recent-groups` p50 5.8ms vs 67.5ms，`Innodb_rows_read` 每 120 请求 10,603 vs 460,579。
翻页两端点不变。`bench/out/`（JFR、原始日志）不入库。
