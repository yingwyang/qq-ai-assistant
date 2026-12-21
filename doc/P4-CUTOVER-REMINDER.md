# P4 向量列退役检查与演练

主线保留 `message_embedding.vector`。V10 和退役后的应用只在 `p4/retire-mysql-vector` 中准备。所有计划任务都不会切换应用、执行 V10 或合并分支。生产变更需要单独确认。

切换基线为 `2026-12-21 17:06:31 +08:00`。最早检查时间为 `2027-01-04 17:06:31 +08:00`，严格门禁任务从当天 17:10 开始每日运行。出现缺失或异常时顺延，日期本身不代表通过。

## 日检与阻塞项

使用 PowerShell 7.2+。`QQAI-Qdrant-Backup` 在 04:15 生成本地加密快照，`QQAI-Qdrant-Stability` 在 04:45 运行 `p4-readiness.ps1 -Daily`。任务依赖用户登录，通过 `run-hidden.vbs` 传回子进程退出码。安装器的 `-UpdateActionsOnly` 只更新已有任务动作。

- 每次探测保存 `qdrant-runtime/stability/stability-*.json`，日检另存 `p4-daily/readiness-YYYY-MM-DD.json`。`p4-readiness-latest.json` 是最近一次汇总。仅把本次执行返回的结果用作判断。
- `-Daily` 仅在当日观测正常且没有损坏证据时返回 0，异常返回 1。严格门禁只在 `readyForP4=true` 时返回 0，未通过返回 2。参数或脚本错误同样禁止继续。
- 按基线时区检查最近 14 个自然日，包含今天。基线后须经过完整 14×24 小时。每天至少一次观测，任何一次异常均使当天不合格。重复执行不能覆盖失败。检查 `missingDays`、`unhealthyDays`、`invalidFiles` 和 `latest.errors`，不要补造历史记录。最新样本不得超过 2 小时。
- 要求活跃模型和维度正确、目标集合为 green、别名指向目标集合、两边非空且精确数量相等。漂移、Outbox 积压与失败、孤儿向量均须为零。预检另做按群和按账号核对。
- 最新快照和清单不得超过 36 小时，校验明文与密文大小和 SHA-256。若备份尝试时间晚于最新成功清单，前一份快照仍新鲜也要报错。先核对计划任务的执行结果，再排查备份模块和导出路径。手动补备可执行 `./deploy/qdrant/backup-snapshot.ps1 -NoRestart`。未启动的任务没有尝试记录，需同时关注计划任务状态。
- 快照点数反映备份时刻，与在线数据分开判断。文件校验不能取代恢复演练。执行端应能读取既有备份密钥，仓库内不保存密钥。

## 候选包演练

先把需要的主线修复同步到候选分支。只允许主线进入候选分支，生产验收前不要反向合并。以下命令从主线根目录运行，要求 JDK 17+、Maven、MySQL 9.5 本机工具和现有 Qdrant Python 虚拟环境。

```powershell
$main = (Get-Location).Path
$p4 = (Resolve-Path ../qq-ai-assistant-p4).Path
$envFile = Join-Path $main 'backend/.env'
Push-Location "$p4/backend"
try {
    mvn -B -ntp clean package
    if ($LASTEXITCODE) { throw '候选包构建失败' }
} finally { Pop-Location }
./deploy/qdrant/p4-dry-run.ps1 -RepoRoot $main -CandidateRoot $p4
```

脚本默认选择主线 `backups/qq_chat-*.sql.qqbak` 中最新文件，也可传 `-BackupFile`。要求密文与明文的 `.sha256` 均存在。脚本验证 HMAC，解密到限权临时目录，启动绑定回环随机端口的独立 MySQL。临时服务禁用事件调度和本地文件导入，客户端不读取生产连接配置。只有实例目录和端口匹配才继续。若宿主机意外断电，先确认临时进程已退出再处理本次 `p4-drill-<随机编号>` 目录。

使用候选包自带的 Flyway、驱动与迁移脚本，要求 V9 成功且唯一待执行版本为 V10。验证 V10 成功、重复迁移执行 0 项及 OPTIMIZE 后实际表空间缩小，对比行数、文本长度和逐行元数据摘要。另从相同备份恢复第二份副本，对比含向量整表校验值、列和版本。`p4-flyway-drill-latest.json` 中 `success` 和 `cleanup` 均须为真。这一步不模拟真实消息接入或并发写入。

## 人工切换前

```powershell
./deploy/qdrant/p4-readiness.ps1 -RequiredDays 14
if ($LASTEXITCODE) { throw '稳定期门禁未通过' }
& "$p4/deploy/qdrant/p4-cutover-preflight.ps1" -RepoRoot $p4 -EnvFile $envFile
if ($LASTEXITCODE) { throw '候选包预检未通过' }
```

预检验证 jar 内 V1 至 V10 和源码逐字节一致，核对 jar 的 SHA-256 与成功演练记录。重建后须重新演练。预检还检查后端 8081、Embedding 8099、Qdrant、MySQL 版本记录、积压和磁盘。普通检查只更新 `p4-cutover-preflight-latest.json`。获批后，在阻断新写入并排空在途任务的维护窗口内，使用同一预检命令附加 `-CaptureBaseline`。仅成功时写入 `p4-cutover-baseline.json`。

按候选分支 `deploy/qdrant/P4-CUTOVER-RUNBOOK.md` 执行现场备份、验证与切换。保持写入隔离，直至验收完成。若无法阻断写入或无法恢复，停止切换。不要手工执行生产 V10。回滚前保存现场并核对基线后的新增数据，避免用旧备份直接覆盖新增消息。

## 离线回归

```powershell
./deploy/qdrant/test-p4-evidence.ps1
../qdrant-runtime/.venv/Scripts/python.exe -B -m unittest discover -s deploy/qdrant
```

这些测试使用临时文件和模拟客户端，不连接业务数据库或 Qdrant。
