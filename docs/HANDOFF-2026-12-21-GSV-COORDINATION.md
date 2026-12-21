# GPT-SoVITS 跨客户端权重协调收口（2026-12-21）

## 目标与结论

解决 `qq-ai-assistant` 与仓库外 DSH 朗读插件共用同一个 GPT-SoVITS 实例时的串音色风险，并保证并发切角色/合成安全。

已完成：

- qq 后端与 DSH 插件 v1.2.4 共用端点级跨进程锁，锁覆盖“切换 GPT/SoVITS 权重 → 全部分片合成 → 返回”。
- 共用原子写入的权重状态文件，记录当前角色和 GPT/SoVITS 权重路径；另一客户端切走后，本端下一次请求会重新加载，不再信任陈旧的进程内记忆。
- 锁采用原子建目录、`owner.json` 心跳续租、租约超时接管；等待超时直接失败，不会带不确定权重硬合成。
- GSV 在背后重启且共享状态陈旧时，首轮合成失败会清空状态、强制重切一次并重试。
- 协调失败按 fail-closed 处理：生产配置缺少 `model-root` 且未显式指定协调目录时拒绝初始化。

## 根因

GPT-SoVITS 的 `/set_gpt_weights`、`/set_sovits_weights` 修改的是实例全局状态，而切权重与 `/tts` 是三个独立 HTTP 请求。

- qq 后端原来只持有 Java 进程内端点锁和 `loadedCharacter` 内存缓存。
- DSH 插件原来只持有 Node 进程内 Promise 链和 `loadedCharacter` 内存缓存。
- 两个进程互不知晓，可交错成：A 切权重 → B 切权重 → A `/tts` → B `/tts`，其中 A 用 B 的权重合成。
- 因此仅把双方都设成“每次重载权重”仍不够；必须先有跨进程互斥，再配合共享状态减少无意义重复加载。

## 协调协议

默认目录：`${gpt-sovits.model-root}/.gsv-coordination`，也可用 `GPT_SOVITS_CROSS_CLIENT_LOCK_DIR` 覆盖。两端必须指向同一目录。

以 `http://127.0.0.1:8000` 为例：

- 端点键：`http_127_0_0_1_8000`
- 锁目录：`http_127_0_0_1_8000.lock/`
- 持有者信息：`http_127_0_0_1_8000.lock/owner.json`
- 共享状态：`http_127_0_0_1_8000.state.json`

锁流程：

1. 双方使用相同的 ASCII 归一化规则生成端点键。
2. 用操作系统原子创建目录获取锁，写 `owner.json`（token、pid、client、acquiredAt）。
3. 持锁期间按心跳刷新 `owner.json` mtime；锁覆盖完整切权重与合成流程。
4. 另一进程发现锁超过租约未刷新即可原子重命名接管；活进程持续刷新，不会因长合成被误判。
5. 等待超过上限直接抛业务错误；DSH Host 映射为 HTTP 503。
6. 释放时校验 token，只有当前持有者才能删除锁目录。

权重状态流程：

1. 在跨进程锁内读取共享状态。
2. 角色名、GPT 路径、SoVITS 路径全部匹配且未强制重载时，可跳过 `set_*_weights`。
3. 不匹配则加载权重，成功后再原子替换状态文件。
4. 若因“共享状态命中”跳过切换后合成失败，则清空状态、强制重切并重试一次。
5. qq 后端重置端点记忆时同时删除本地与共享状态；DSH 插件使用不同状态或目录时会重新加载。

## 配置

### qq 后端

```yaml
gpt-sovits:
  force-weight-reload: ${GPT_SOVITS_FORCE_WEIGHT_RELOAD:true}
  cross-client-lock-enabled: ${GPT_SOVITS_CROSS_CLIENT_LOCK_ENABLED:true}
  cross-client-lock-dir: ${GPT_SOVITS_CROSS_CLIENT_LOCK_DIR:}
  cross-client-lock-timeout-ms: ${GPT_SOVITS_CROSS_CLIENT_LOCK_TIMEOUT_MS:60000}
  cross-client-lock-stale-ms: ${GPT_SOVITS_CROSS_CLIENT_LOCK_STALE_MS:60000}
  cross-client-lock-heartbeat-ms: ${GPT_SOVITS_CROSS_CLIENT_LOCK_HEARTBEAT_MS:5000}
```

后端默认仍每次重载权重；协调锁保证它与 DSH 请求不会交错。

### DSH 朗读插件 v1.2.4

插件目录：`D:\ai\Documents\qq-web\dsh-plugins\dsh-voice-read`

```yaml
config:
  crossClientLockEnabled: true
  crossClientLockDir: ''            # 默认 ${modelRoot}/.gsv-coordination
  forceWeightReload: false          # 用共享状态省掉同角色重复加载
  lockWaitTimeoutMs: 300000
  crossClientLockStaleMs: 60000
  crossClientLockHeartbeatMs: 5000
```

插件浏览器侧仍按 ≤120 字分块流式播放；连续分块之间若没有其他客户端插队，会复用共享状态，若 qq 后端在中间切走，则下一块自动重切回目标角色。

## 代码变更

qq 仓库：

- 新增 `backend/src/main/java/com/qqai/service/GsvCrossProcessCoordinator.java`
- 修改 `GptSovitsService`：端点持有协调器；切角色、合成、重置、陈旧重试均在锁内；端点诊断增加锁路径与共享角色
- 修改 `application.yml` 与测试配置
- 新增 `TtsCrossClientCoordinationTest`，并让现有端点池测试显式关闭协调以保持“独占实例”测试语义

仓库外 DSH 插件：

- 新增 `coordinator.js`，与 Java 端使用同一目录名、端点键与 JSON 字段
- 修改 `index.js` 接入共享锁、状态读取/写入、陈旧重试与 503 超时
- 版本升至 `1.2.4`，更新 README 与 `cordis.patch.yml` 配置说明
- 新增 `test/coordinator.test.mjs`、`test/plugin-host.test.mjs`

## 验证结果

### 自动化

- DSH 插件 `npm test`：**7/7 通过**，覆盖共享状态、锁超时、真实子进程持锁、陈旧锁接管、两个插件 Host 并发访问一个假 GSV、GSV 重启重试、超时 503。
- Java 定向回归：TTS 相关 41 项通过；加 `ErrorLeakGuardTest` 共 **45/45 通过**。
- 后端全量：`749 项 / 1 失败 / 0 错误 / 1 跳过`。唯一失败为 `InviteCodeServiceIntegrationTest.listReturnsNewestFirstAndValidationRejectsBadCreate` 的创建时间同刻排序断言，单独重跑仍失败，与本次 GSV 改动无关。
- `mvn -o -B -ntp -q -DskipTests package` 通过。

### 真实 GSV 交替与并发

探测使用运行中的 `http://127.0.0.1:8000`，Java `GptSovitsService` 与独立 Node 插件 Host 共用临时协调目录：

1. Java `Kisaki`：有效 WAV，`204,844` bytes；共享状态变为 `Kisaki`。
2. Node `Eustia`：有效 WAV，`161,324` bytes；共享状态变为 `Eustia`。
3. Java `Kisaki`：共享状态命中失败，实际重切回 `Kisaki`；有效 WAV，`179,244` bytes。
4. Node `Kisaki`：共享状态一致，有效 WAV，`163,884` bytes。
5. 并发 Java `Eustia` + Node `Kisaki`：两者均返回有效 WAV；总墙钟 `6,463ms`；最终共享状态为后完成的 `Kisaki`。

### 本地运行

- `8081` 已用本次新 jar 启动，健康检查 `status=ok`。
- 启动日志确认协调目录为 `D:\ai\Documents\qq-web\GPT-SoVITS-v5\.gsv-coordination`。
- `5173` 前端开发服务随看门狗恢复。
- `3080` DSH 当前进程启动于 `11:14:57`，晚于 `index.js`/`coordinator.js` 的 `11:13:46` 更新，Host 代码已加载新版。

## 剩余边界

- 协议基于本机共享目录锁，面向同一台主机、同一本地文件系统；不要放到不可靠的网络共享盘上做跨主机锁。
- 只有同样执行该协议的客户端才受保护。若还有未知脚本直接调用 GSV，应改成该协议、让 GSV 独占，或分配独立 GSV 实例/端口。
- GPT-SoVITS 不提供“当前权重”查询。共享状态在 GSV 背后重启后会陈旧；请求报错可自动重切重试，若出现“成功但错误”而需要人工重置，可调用 qq 后端端点 reset 或删除对应 `.state.json`。
- 本轮未提交、未推送。
