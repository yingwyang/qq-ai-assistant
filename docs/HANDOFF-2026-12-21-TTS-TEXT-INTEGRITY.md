# qq-ai-assistant 朗读文本错乱问题交接报告

- 日期：2026-12-21
- 范围：`qq-ai-assistant` 的 GPT-SoVITS（GSV）朗读链路，只做调查与交接，**本报告没有修改业务代码**
- 基线：`main`（HEAD `3e7e10a`）＋当前工作区已有未提交改动；行号以交接时工作区为准
- 相关背景：DSH 朗读插件已定位并修复的两类问题——① 过长文本单次送 GSV 会漏读/串读；② Markdown 清洗误伤原文（下划线、跨行粘连等）

## 一句话结论

`qq-ai-assistant` 会复现「读出来的内容与原文不一致」，但主因与 DSH 插件略有不同：

1. **前端 `toSpeechText()` 对渲染后的纯文本做全局符号清洗**，确定会删掉下划线、`*`、`>`、`~`、`#`、反引号、引号/括号等，路径、变量名、URL、数学比较会被改坏。
2. **后端 `cleanTextForTTS()` 再清一次**：删掉全部 `_` / `*`、整段行内代码，并把每个 `/`、`\` 替换成「或」，URL/路径会被改成不可读文本。
3. **长文本截断在 qq 后端已有默认防护**：`application.yml` 默认 `chunk-max-chars: 120` 并逐片合成拼接；但环境变量可以把它改大或设 `<=0` 关闭，需要守住这个不变量。
4. **音色串台风险**：DSH 插件当前直接调用 GSV（v1.2.3），而 `qq-ai-assistant` 后端自己缓存了每个 GSV 端点“已加载的角色”。两者混用同一 GSV 实例时缓存会失步，不表现为文本乱，而是音色错。

## 当前调用链

```text
AstrBotChat.vue:2278  handleVoiceAction(message)
  → toSpeechText(message.text)                       // frontend/src/utils/ttsText.js:63
      → markdownToSpeech(raw)                        // frontend/src/utils/markdownText.js:62
      → normalizeSpeech(...)                         // frontend/src/utils/ttsText.js:17
  → systemApi.generateVoice(plainText, character)     // AstrBotChat.vue:2283
  → 后端 POST /api/system/tts
  → GptSovitsService.generateVoice(...)
      → generateVoiceLocked(...)                     // GptSovitsService.java:477
          → cleanTextForTTS(text)                    // GptSovitsService.java:652
          → TtsAudioUtil.splitIntoChunks(text, chunkMaxChars) // GptSovitsService.java:511
          → POST GSV /tts × N → concatWav            // TtsAudioUtil.java:38 / :91
```

另一条官方群语音发送链走 `GptSovitsTtsAdapter.synthesize()` → 同一个 `GptSovitsService.generateVoice()`，**不经过前端 `toSpeechText`**，只受后端 `cleanTextForTTS()` 影响。

## 实跑证据：原文本 vs 前端输出

以下是用当前工作区实际 `toSpeechText()` 跑出的结果（`node --input-type=module`，无修改代码）：

| 原文本（节选） | 前端 `toSpeechText()` 实际输出 |
| --- | --- |
| ``调用 `GET /__dsh_voice_read/tts` 取得语音。`` | `调用 GET /dshvoiceread/tts 取得语音。。` |
| `字段 qqai_token 和 user_id 不要丢下划线。` | `字段 qqaitoken 和 userid 不要丢下划线。。` |
| `比较 a < b 与 x > y，乘除 2 * 3、路径 /uploads/tts/...，版本 1.2.3。` | `比较 a < b 与 x y，乘除 2 3、路径 /uploads/tts/...，版本 1.2.3。。` |
| ``他说「不要乱改」，然后打开 `__init__.py`。`` | `他说不要乱改，然后打开 init.py。。` |
| `网址 https://example.com/a_b ，文件 D:/ai/test_file.py 。` | `网址 https，//example.com/ab，文件 D，/ai/testfile.py。。` |
| 多行英文 `Hello world. Next sentence!\n\nNew paragraph?` | `Hello world. Next sentence!。New paragraph?。` |

前 5 行的前端输出再经过后端 `cleanTextForTTS()`（按代码推演）：

- 第 1 行：`/` 再被逐个换成「或」→ `调用 GET 或dshvoiceread或tts 取得语音。`
- 第 3 行：`/uploads/tts/...` → `或uploads或tts或……`；`、` → `，`
- 第 5 行：`https，//example.com/ab，文件 D，/ai/testfile.py。` → `https，或或example.com或ab，文件 D，或ai或testfile或py。`（点保留，斜杠全变「或」）
- 末尾 `。。` 会被后端合并成 `。`，这一处属于预期收尾

## 根因定位

### P0-1 前端「兜底去符号」误伤正文

`frontend/src/utils/ttsText.js` 在 `markdownToSpeech()` 已经产出纯文本后，又执行：

- `:29` `text.replace(/[#>*_~`]/g, '')` —— 删除**所有** `_ * > ~ #` 和反引号
- `:31` 删除直/弯引号与 `「」『』[]【】`
- `:33` 删除 `·•▪▫◦`
- `:35` 删除圆括号
- `:39` 全角/半角冒号改逗号
- `:48` 换行改逗号（标题、列表等结构语义已由 `markdownToSpeech` 加过句号，所以常见 `。。`，后端会合并）
- `:52` 删除部分 emoji
- `:63-65` `toSpeechText = normalizeSpeech(markdownToSpeech(raw))`

`markdown-it` 已经按 Markdown 结构处理标题、列表、强调、链接；`:29` 这些全局替换不是只针对 Markdown 标记，而是在读**正文数据**：

- `snake_case` / `__init__.py` / `/__dsh_voice_read/tts` 丢下划线
- `x > y` 的 `>`、`2 * 3` 的 `*` 被删，比较/乘法语义丢失
- URL 的 `:` 变逗号、下划线被删
- 引号/括号/破折号是否一律删除属于产品决策，但当前是无差别作用于纯文本，建议至少保护代码/URL/路径/公式；引号删除本身是现有测试锁定的行为（见 `frontend/scripts/check-markdown-text.mjs`）

### P0-2 后端 `cleanTextForTTS()` 二次清洗继续破坏正文

`backend/src/main/java/com/qqai/service/GptSovitsService.java:652` 起（由 `generateVoiceLocked` 在 `:477` 调用）：

- `:671` `replaceAll("_{1,3}", "")`、`:670` `replaceAll("\\*{1,3}", "")`：全局删下划线/星号，与前端问题叠加且官方 TTS 链路直接受影响
- `:672-673` `` replaceAll("`[^`]+`", "") ``：删除整段行内代码；与前端行为不一致（前端 `markdownToSpeech()` 只去 `<code>` 标签、保留文字，后端遇到原始 Markdown 时会把代码内容整个删掉）
- `:717` `replaceAll("[/\\\\]", "或")`：每个正/反斜杠都变「或」，URL、文件路径、日期、`a/b` 数学都失真；原意只是让「编号/选项」读得顺
- `:658` `<[^>]+>` 删除任意尖括号对（HTML 标签与 `a < b > c` 这类比较文本需区分）
- `:664` `#{1,6}\s*` 删除任意 `#`（`C#`、issue 号也会受影响）
- `:678-695` 按行处理并给非空行之间补「。」——方向正确（防跨行粘连），保留
- 其余标点归一（顿号/分号/冒号→逗号、`...`→`……`、句末整句标点收敛、去引号/emoji 等）多为既有产品契约，不要整段推翻；应把「结构/语义数据保真」与「纯朗读标点优化」拆开

### P1-1 长文本截断：后端默认已防，但配置可被绕过

- `application.yml:175`：`chunk-max-chars: ${GPT_SOVITS_CHUNK_MAX_CHARS:120}`；注释记录过实测「单段超过约 120 字时 GSV 提前结束、音频明显短于文本（Hazel 200 字只出 17.8s）」；`:179` `parallel-infer` 默认开、`:181` `split-bucket` 默认关、`:183` `fragment-interval-ms:120`
- `TtsAudioUtil.java:38` 的切分：窗口末尾先找 `。！？!?；;：:.\n`，找不到退到 `，,、`，仍找不到才硬切（`limit - 1`）；`GptSovitsService.java:511` 逐片合成，`concatWav` 拼回 WAV 并加 120ms 静音
- DSH 插件侧实测补充：260 字同一段一次请求只出 **13.16s** 音频；拆成 99/70/91 三片后合计 **51.32s**，确为严重漏读/串读
- 风险点：`GptSovitsService.java:125` 的 `@Value` 兜底值是 **400**（与 yml 120 不一致），且 `chunkMaxChars <= 0` 表示关闭分片；若部署环境用 `GPT_SOVITS_CHUNK_MAX_CHARS` 调大/调成 0，或某条路径未加载 yml，长文本截断会回来。建议运行时把有效上限钳制到 ≤120（或启动校验拒绝 >120 / ≤0），并加测试锁定

### P1-2 音色缓存与 DSH 插件直连 GSV 冲突（非文本错乱，但会“串音色”）

- 后端 `GptSovitsService.TtsEndpoint.loadedCharacter`（`:280`、`:289-308` 等）认为“某 GSV 实例当前加载的就是上次记录的角色”，命中缓存后跳过 `/set_gpt_weights`、`/set_sovits_weights`
- 当前 DSH 朗读插件 v1.2.3 已不经 8081 后端，直接由 DSH Host 调 `127.0.0.1:8000` 的 GSV 并自行切权重、也缓存自己的已加载角色
- 两个客户端共用同一 GSV 实例时，任一方切换角色都会让另一方缓存失效：下一次可能用旧角色的权重/参考 prompt 合成新选择的音色。**只跑一个客户端（只 qq-ai-assistant 或只 DSH 插件）不会触发**；要同时用请给它们分 GSV 端口/实例，或改造成不复用进程内缓存（每次确认/重载权重），或由统一代理独占 GSV

## 修复建议（交给下一个 session）

1. **先加失败用例再改**：为上述表格建立前端单测与后端 `TtsTextCleaningTest` / `TtsAudioUtilTest` 覆盖，明确「原文本 → 朗读文本允许变化清单」。
2. **前端只按结构去 Markdown，不对正文做全局字符删除**：
   - 删掉/替换 `ttsText.js:29` 一类全局 `[#>*_~`]` 清理；Markdown 由 `markdownToSpeech()` 的 AST/渲染结构处理
   - 强调 `_..._`/`*...*` 只在真正的配对、分词边界处理，绝不删标识符内部符号
   - 行内代码 `code_inline` 保留原文（或产品决定整段跳过，但前后端要一致）；URL/路径/公式内容建议保护，不参与引号括号外围清洗
   - 比较符/乘号等正文符号保留；冒号、标点、换行停顿仅在文本节点层按需做，不碰代码/URL
3. **后端做幂等、上下文感知的朗读规范化**：
   - 去掉无边界 `_{1,3}`、`\*{1,3}` 全局删除；保留 `snake_case`、路径、版本号
   - `/\\`→「或」只对明确的中文并列场景（或取消该转换），URL/路径/数学中的斜杠保留或整体按 URL 规则读出
   - `<[^>]+>` 只删真实 HTML 标签；`C#`、issue 号保护；行内代码内容与前端策略统一
   - 保留已有的行间补「。」、连用标点收敛、结尾清理、120 字分片和 120ms 拼接间隔
4. **分片不变量**：`chunkMaxChars` 默认/上限 ≤120（校验 `GPT_SOVITS_CHUNK_MAX_CHARS`），`<=0` 不应在生产悄悄关闭；`@Value` 兜底同步成 120
5. **缓存**：若短期仍允许 DSH 直连，qq 后端与 DSH 插件至少一方不要依赖长期 `loadedCharacter` 缓存；或文档明确两者不要共用同一 GSV 端口
6. **验收标准**：
   - 前端守卫 `node frontend/scripts/check-markdown-text.mjs` 和新增断言通过
   - 后端 `mvn -o -q "-Dtest=TtsTextCleaningTest,TtsAudioUtilTest" test` 和新增断言通过
   - 对下列样例，前端输出和后端输出均满足右侧期望：
     - `` `GET /__dsh_voice_read/tts` `` → 保留下划线路径（或按明确策略跳过；不得变成 `/_dshvoice_read` 或 `GET 或dshvoice…`）
     - `qqai_token`、`user_id`、`__init__.py` → 原样
     - `a < b`、`x > y`、`2 * 3` → 原样
     - `https://example.com/a_b`、`D:/ai/test_file.py` → 路径内容不被「或」拆坏
     - 标题/列表项换行 → 有停顿且不粘词（如不出现「免费即时GSV」「Kago选择」）
     - 长文本每片 ≤120 字，拼接顺序完整；不得因设置环境变量意外关闭分片

## 现有测试现状（交接时）

- `frontend/scripts/check-markdown-text.mjs`：7 个样例全部通过（未覆盖下划线、URL、路径、比较符/乘号）
- `mvn -o -q "-Dtest=TtsTextCleaningTest,TtsAudioUtilTest" test`：通过（`TtsTextCleaningTest` 5 个用例偏向引号/实体/项目符号收敛，未断言标识符与 URL 保真）
- 因此「测试绿」不能说明朗读文本与原文本无差异，需要补充上面的保真断言
- 工作区提示：`AstrBotChat.vue`、`api.js` 等已有用户未提交改动；接手 session 不要 `git reset/checkout` 这些文件，也不要把本报告当作已修复代码
