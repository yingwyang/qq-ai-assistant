---
title: 插件架构
description: Groovy AI 回复文本插件的加载、排序、链式处理、内置脚本与编写边界
updated: 2026-12-17
---

## 插件引擎的职责

这里的插件指 `backend/plugins/` 下的 Groovy 脚本，由 `com.qqai.plugin.PluginManager` 加载，用来整理 AstrBot 返回给界面的 AI 文本。它不负责启动 NapCat、AstrBot 等外部进程，也不等同于 `com.qqai.component` 的组件编排。组件控制见[架构说明](architecture)。

插件只有一个接口 `com.qqai.plugin.AiResponsePlugin`：

```java
public interface AiResponsePlugin {
    String name();
    int order();
    boolean supports(String contentType, Map<String, Object> context);
    String format(String text, Map<String, Object> context);
}
```

- `name()` 是插件显示名，用于加载日志，不要求与文件名相同。
- `order()` 决定执行顺序，数值越小越先执行。相同数值的先后没有额外业务优先级，内置插件使用互不相同的值。
- `supports(contentType, context)` 在每次应用文本前询问是否处理。`PluginManager.applyPlugins` 当前固定传 `contentType="text"`，返回 `false` 就跳过。`context` 由调用处提供，内置脚本不依赖其中具体键；自定义脚本若读取 `source`、`groupId` 等值要先判空，不要假设每个调用点都提供同样信息。
- `format(text, context)` 接收当前文本并返回处理后的文本。返回内容会成为下一插件的输入；不应修改入参对象之外的服务状态，也不主动发网络请求。

## 加载过程

`PluginManager` 使用 `@Value("${app.plugin.dir:plugins}")` 读取目录。相对路径相对 JVM 的 `user.dir` 解析，从 `backend/` 启动时实际读取 `backend/plugins/*.groovy`；配置绝对路径时读取指定目录。脚本不是打进 jar 的资源，分发时要把脚本目录与运行目录一起部署。

`@PostConstruct` 阶段执行 `loadPlugins()`：

1. 以当前线程上下文类加载器创建 `GroovyClassLoader`。
2. 清空内存里的插件列表，读取配置目录。目录不存在时记录警告并跳过，应用继续启动。
3. 只扫描文件名以 `.groovy` 结尾的文件，逐个 `parseClass(file)` 并调用无参构造实例化。
4. 实例实现 `AiResponsePlugin` 才加入列表；不实现接口只警告并跳过。单个文件编译失败、构造抛异常也都记录错误后跳过，不阻断其他插件或应用启动。
5. 按 `order()` 升序排序，并记录“共加载 N 个 AI 回复格式化插件”。

加载在应用启动时完成，没有定时重扫、文件监听或 HTTP 管理接口。修改或新增脚本后重启后端生效。`loadPlugins()` 是 `synchronized` 的 public 方法，可由后端内部代码再次调用，但没有配套的启停、卸载、版本隔离或热更新机制。并发请求进行文本处理时重新加载也不会自动替换已经持有的旧实例。

## 文本处理链

`applyPlugins(text, context)` 的行为是顺序串联：

1. 文本为 `null` 或插件列表为空时，原样返回。
2. 遍历已排序插件，对当前结果调用 `supports("text", context)`。
3. 支持时调用 `format(当前结果, context)`，把返回值作为下一轮输入。
4. 某个插件在 `supports` 或 `format` 中抛异常，记录错误并跳过该插件，保留异常前的文本，继续后续插件。
5. 返回最后一个成功处理后的文本。

当前调用点都在 `AstrBotController`：AstrBot 回调处理、六维分析、选中消息分析和网页 AI 对话发送收尾共四处。它处理的是这些路径准备返回给网页的文本。QQ 群自动回复、私聊回复、群日报、AI 摘要结构化字段、TTS 文本和官方渠道消息不经过这条插件链；插件也不会改变模型选择、人格、会话存储或积分结算。需要改变组件或渠道行为时，应改对应业务代码，不是在 Groovy 脚本里加路由。

## 内置脚本

仓库 `backend/plugins/` 随附四个脚本，启动后从 `backend/` 工作目录读取。顺序与作用如下：

| 顺序 | 文件与类 | 触发条件 | 处理结果与限度 |
| --- | --- | --- | --- |
| 50 | `TocMarkerPlugin.groovy`，`TocMarkerPlugin` | 文本未包含 `[TOC]`，且存在行首 `#{1,6}` 后跟空白、文字的 Markdown 标题。 | 在整段前插入 `[TOC]` 与空行，供前端渲染目录。没有标题或已有标记时不变。围栏代码块里的 `#` 行也可能被该正则当成标题。 |
| 100 | `AutoLinkPlugin.groovy`，`AutoLinkPlugin` | 文本中存在不紧跟在 `](` 后的 `http://` 或 `https://` 地址。 | 把裸 URL 包成 `[url](url)`。已写成 Markdown 链接的目标不重复包；带成对括号、引号等复杂边界的 URL 可能只匹配其中一部分，插件也不检查链接可访问性。 |
| 200 | `SummaryCardPlugin.groovy`，`SummaryCardPlugin` | 任意行的行首为“摘要：”“摘要:”“Summary:”或“Summary：”后跟内容。 | 将该行替换为 `<details><summary>摘要：标题</summary>` 与正文的折叠块。它按行匹配，不负责转义标题中的 HTML 标记。 |
| 1000 | `MarkdownCleanerPlugin.groovy`，`MarkdownCleanerPlugin` | 每次文本链走到最后都会执行。 | 用正则删除形如含十六进制 `id` 的工具调用 JSON 残留，把三个及以上连续换行合成两个，并去掉首尾空白。基于模式的兜底清理，不保证覆盖所有模型输出格式。 |

处理顺序是 50、100、200、1000：先标目录，再把裸链接转 Markdown，再把摘要行变成折叠卡，最后清残留并整理空行。HTML 中 `details`、`summary` 是否允许渲染由前端 Markdown 渲染与清理策略决定；插件链不是安全过滤器，不应把不可信 HTML 直接注入页面。

## 编写自定义脚本

在 `app.plugin.dir` 指向的目录新增一个 `.groovy` 文件，实现接口即可。下面示例在文本末尾追加编辑注记，已在文本中时跳过：

```groovy
import com.qqai.plugin.AiResponsePlugin

class TailNotePlugin implements AiResponsePlugin {

    String name() { 'TailNotePlugin' }

    int order() { 500 }

    boolean supports(String contentType, Map context) {
        contentType == 'text'
    }

    String format(String text, Map context) {
        if (text == null) {
            return text
        }
        if (text.contains('[编辑注记]')) {
            return text
        }
        return text + '\n\n[编辑注记] 本回复仍在核对中。'
    }
}
```

放好文件后从 `backend/` 重启后端。日志应出现加载该插件及最终数量；若没加载，先查目录、编译错误、无参构造与接口实现，再确认请求走的是上文四个调用点之一。调试插件时可先临时让 `supports` 返回 `false` 观察差异，或把 `order` 放在 1000 之前避免清理步骤改变期望结果。不要依赖未验证的上下文字段，不要给脚本传入密钥。

Groovy 脚本在后端 JVM 内以应用权限直接执行，没有沙箱、独立进程、权限清单或资源隔离。只部署能审查、可信任的脚本；脚本能访问文件系统、网络和 Spring 上下文中的可触达对象，也能无限循环或占满内存。异常跳过只能保证单个插件出错时其他文本处理继续，不能兜底刻意破坏或死循环的脚本。当前也没有插件级启用开关或管理 API，禁用某个脚本的直接办法是移出插件目录并重启后端。
