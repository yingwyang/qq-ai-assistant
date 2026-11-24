# 架构与数据流图（Mermaid）

> 面向答辩与二次开发。图用 Mermaid 编写，GitHub / VS Code（Markdown Preview Mermaid）/ Typora 可直接渲染。
> 事实来源：`backend/src/main/resources/application.yml`、`config/RabbitMQConfig.java`、`capability/im`、`adapter/im`。

## 1. 系统上下文

```mermaid
flowchart LR
  U1[QQ 群成员] -->|群/私聊消息| IM[QQ 客户端]
  IM -->|注入/协议| CH[IM 渠道<br/>NapCat / SnowLuma]
  IM -->|官方 OpenAPI| OFF[QQ 官方机器人平台]
  CH -->|OneBot webhook / WS| BE[平台后端<br/>Spring Boot :8081]
  OFF -->|Webhook / WebSocket| BE
  U2[网页用户] -->|HTTP / WebSocket| FE[前端 Vue :5173]
  FE --> BE
  BE --> DB[(MySQL<br/>qq_chat)]
  BE --> MQ[(RabbitMQ)]
  BE --> FS[(本地文件<br/>uploads/images)]
  BE --> AI[AstrBot :6185]
  BE --> TTS[GPT-SoVITS :8000]
```

## 2. 部署与端口

```mermaid
flowchart TB
  subgraph 用户侧
    QQ[QQ 客户端]
    WEB[浏览器]
  end
  subgraph 本机
    NC[NapCat<br/>6100 / 6099]
    SL[SnowLuma<br/>3000 / 3001 / 5099]
    BE[后端 8081]
    FE[Vite 5173]
    DB[(MySQL 3306)]
    MQ[(RabbitMQ 5672)]
    AB[AstrBot 6185]
    GS[GPT-SoVITS 8000]
  end
  QQ --> NC
  QQ --> SL
  NC --> BE
  SL --> BE
  WEB --> FE
  FE -->|/api 代理| BE
  BE --> DB
  BE --> MQ
  BE --> AB
  BE --> GS
```

## 3. 数据流图 Level 0（上下文）

```mermaid
flowchart LR
  E1[QQ 用户] -->|消息/事件| P0((QQ AI 平台))
  E2[网页用户] -->|登录/浏览/发送| P0
  P0 -->|AI 回复/语音/文件| E1
  P0 -->|页面数据/实时推送| E2
  P0 <-->|读写| D1[(MySQL)]
  P0 <-->|异步任务| D2[(RabbitMQ)]
  P0 <-->|媒体文件| D3[(本地磁盘)]
```

## 4. 数据流图 Level 1（消息主链路）

```mermaid
flowchart LR
  IN[入站 webhook] --> P1[1. 校验与解析<br/>签名/Token/CQ/段]
  P1 --> P2[2. 幂等入库<br/>messages]
  P2 --> P3{含媒体?}
  P3 -->|是| Q1[[media.download.queue<br/>voice.transcode.queue]]
  Q1 --> P4[3. 下载/转码<br/>回填 content]
  P4 --> P5[4. WS 推送<br/>new_message / message_update]
  P3 -->|否| P5
  P2 --> P6[5. 未读与会话<br/>group_read_state / chat_groups]
  P2 -.可选.-> P7[6. AI 摘要<br/>ai.analysis.queue]
  P5 --> FE[前端]
```

## 5. 时序：群消息入站到网页

```mermaid
sequenceDiagram
  autonumber
  participant QQ as QQ 客户端
  participant CH as NapCat / SnowLuma
  participant WH as RootWebhookController
  participant MS as MessageService
  participant DB as MySQL
  participant MQ as RabbitMQ
  participant WS as WebSocket
  participant FE as 前端

  QQ->>CH: 群消息
  CH->>WH: POST /api/napcat/webhook
  WH->>WH: 校验 Token / X-Signature
  WH->>WH: parseLightweight（CQ/段/媒体任务）
  WH->>MS: saveMessage（(groupId,messageId) 幂等）
  MS->>DB: INSERT messages
  MS->>WS: broadcast new_message
  WS-->>FE: 实时消息
  alt 含图片/语音
    WH->>MQ: media.download / voice.transcode
    MQ-->>MS: 消费者下载/转码
    MS->>DB: UPDATE content/mediaPending
    MS->>WS: broadcast message_update
    WS-->>FE: 更新媒体
  end
```

## 6. 时序：网页发送（文本/文件/转发/表情/戳）

```mermaid
sequenceDiagram
  autonumber
  participant FE as 前端
  participant GC as GroupController
  participant OM as OutboundMediaService
  participant GW as ImGateway
  participant CH as 渠道实现
  participant DB as MySQL

  FE->>GC: POST /groups/{id}/send | send-media | send-forward | poke | reaction
  GC->>GC: checkGroupAccess + 限流
  alt 文本/@/引用
    GC->>OM: buildTextSegments
    OM->>GW: sendGroupSegments
  else 媒体/文件
    GC->>OM: sendMedia（群或 private_）
    OM->>GW: uploadGroupFile / uploadPrivateFile
  else 合并转发
    GC->>GW: sendGroupForward
  else 表情/戳
    GC->>GW: setMessageReaction / sendGroupPoke
  end
  GW->>CH: OneBot / 官方 API
  CH-->>GW: retcode / message_id
  GW-->>GC: 结果
  GC->>DB: 审计（可选落库）
  GC-->>FE: 200 / 4xx / 503
  Note over CH,FE: 自己发送的消息由渠道回传<br/>经正常入站链路入库，避免重复
```

## 7. 时序：官方被动回复 + TTS

```mermaid
sequenceDiagram
  autonumber
  participant OFF as 官方 Webhook
  participant IG as OfficialMessageIngestService
  participant AB as AstrBot
  participant RS as OfficialReplyService
  participant SQ as OfficialReplySequencer
  participant API as 官方 OpenAPI

  OFF->>IG: 群 @ 消息（msg_id）
  IG->>AB: 生成回复
  AB-->>IG: 文本
  IG->>RS: 发送
  RS->>SQ: 分配 msg_seq
  RS->>API: POST /v2/groups/{openid}/messages
  API-->>RS: 成功 / 40054005（去重）/ 40034024（msg_id 失效）
  Note over RS: 语音走两步：<br/>files 上传拿 file_info → msg_type=7
```

## 8. 状态：官方网关连接

```mermaid
stateDiagram-v2
  [*] --> DISCONNECTED
  DISCONNECTED --> CONNECTING: connect()
  CONNECTING --> IDENTIFYING: Hello(op=10)
  IDENTIFYING --> READY: READY(op=0)
  READY --> RESUMING: 断线重连
  RESUMING --> READY: RESUMED(op=6)
  RESUMING --> IDENTIFYING: 6s 无响应 / op=9
  IDENTIFYING --> FAILED: 鉴权失败(11298/40023002)
  FAILED --> DISCONNECTED: 重新配置
```

## 9. 状态：组件生命周期

```mermaid
stateDiagram-v2
  [*] --> STOPPED
  STOPPED --> STARTING: start
  STARTING --> RUNNING: 探测通过
  STARTING --> FAILED: 启动失败/超时
  RUNNING --> DEGRADED: 探测失败
  DEGRADED --> RUNNING: 探测恢复
  RUNNING --> STOPPING: stop
  DEGRADED --> STOPPING: stop
  STOPPING --> STOPPED: 进程退出
  FAILED --> STARTING: 重试
```

## 10. ER：核心数据表

```mermaid
erDiagram
  USERS ||--o{ USER_QQ_BINDINGS : "绑定"
  USERS ||--o{ CHAT_GROUPS : "拥有(owner_qq)"
  CHAT_GROUPS ||--o{ MESSAGES : "包含"
  MESSAGES ||--o{ MESSAGE_REACTIONS : "表情"
  MESSAGES ||--o{ GROUP_READ_STATE : "未读"
  USERS ||--o{ USER_OFFICIAL_BOTS : "官方配置"
  USERS ||--o{ OFFICIAL_GROUP_BINDINGS : "openid 绑定"
  USERS ||--o{ CREDIT_TRANSACTIONS : "积分流水"
```

## 11. 使用建议

- 答辩讲解顺序：图 1（全局）→ 图 4（数据流）→ 图 5（入站时序）→ 图 6（出站时序）→ 图 8/9（状态机）。
- 讲「为什么这样分层」时配合 `doc/THESIS-GUIDE.md` 的六条关键流程。
- 图与代码不一致时以代码为准，并回改本文件。
