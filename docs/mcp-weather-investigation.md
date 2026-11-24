# MCP 天气查询问题排查

排查日期：2026-11-24（Asia/Shanghai）。修复分支：`fix/mcp-weather-query`。

## 已确认的底层缺陷

项目实际使用 `langchain4j-community-dashscope:1.1.0-beta7`。该版本的
`QwenHelper.toQwenMessages(...)` 默认开启消息清洗。
在其 `messageAccumulator()` 中，遇到 `TOOL_EXECUTION_RESULT` 时，会不断删除末尾消息，
直到最后一条是带工具调用的 AI 消息。这错误地假定一条 AI 消息只能跟一条工具结果。

当模型同轮调用搜索和时间等多个工具时：

```text
AI: 调用 webSearchPro、getCurrentTimeInShanghai
Tool: webSearchPro -> 天气结果
Tool: getCurrentTimeInShanghai -> 当前时间
```

默认清洗后只剩时间结果，天气结果在发给千问前已经丢失；交换两种工具顺序，则丢失时间结果。
这可以导致应用成功执行了 MCP 搜索，模型却看不到天气数据，或使用训练日期、错误日期检索。
同步与流式模型共享此缺陷。

真实调用中已观察到：模型同轮请求时间和搜索，适配器随后打印
`Tool execution result should follow a tool execution request message. Drop duplicated message`，
并删除有效的时间工具结果。还观察到生成了 `2023-11-24` 的搜索词，尽管系统日期为 `2026-11-24`。

修复：在 `DashScopeModelConfig` 的两个模型中设置
`QwenChatRequestParameters.builder().enableSanitizeMessages(false).build()`，
完整传递 LangChain4j 已经组织好的工具消息，不更换依赖版本。
这关闭的是该版本有缺陷的消息排序清洗，不影响项目的 `SafeInputGuardrail`。

截图本身没有后端工具日志，因此不能断言截图那一轮一定触发了此路径；
上述是本次源码核对和实测确认、能够解释该现象的底层缺陷。

## 同时发现的链路问题

1. 原提示词将“天气”列为可以直接回答的普通日常问题，又在后文要求实时信息必须搜索，存在冲突。
2. 未注入当前日期，也未要求等待时间工具结果后再生成搜索词。
   实测曾将 2026-11-23 文章中的“今天”当作 2026-11-24 的天气。
3. `search_recency_filter=oneDay` 过滤的是网页发布时间，不是预报适用日期；
   多日前发布、覆盖今天的预报可能因此被排除。
4. `McpToolProvider` 默认 `failIfOneServerFails=false`。
   运行期工具发现异常可被忽略，模型会在没有搜索工具的情况下继续作答。
   原来启动时检查工具数量无法保证之后每次请求都能获取工具。
5. 智谱实测返回的搜索摘要存在 JSON 字符串嵌套编码；原来直接转交模型，缺少结果规范化及执行日志。

对应修改：消除提示词冲突、注入动态日期、明确时序和预报日期核验、无有效结果时更换引擎重试；
工具发现失败不再静默忽略；增加 `McpSearchToolExecutor` 处理嵌套 JSON、空结果提示及执行日志；
将 MCP client 交由 Spring 管理关闭，初始化工具检查失败时释放连接。
日志只记录工具名、调用 ID、耗时及结果长度，不记录密钥、搜索参数或完整搜索结果。

## 验证

不依赖外部模型或数据库的回归命令：

```powershell
mvn test "-Dtest=DashScopeToolMessagesTest,McpToolConfigTest,McpSearchToolExecutorTest,WeatherPromptTest"
```

共 22 项回归：

- 同步及流式千问模型分别覆盖时间在前、搜索在前两种顺序；检查实际生成的 DashScope 请求，确认两条结果及调用 ID 均保留。
- 工具发现失败必须上抛，不能得到空工具集合后继续假装查询成功。
- 工具参数和会话 ID 原样传递、嵌套 JSON 解析、中文及日期保留。
- 空结果提示重试，真实异常继续传播，不改写成“没有天气数据”。
- 系统日期模板实际解析，包含北京时间工具及再次搜索要求。

2026-11-24 使用本地配置进行了真实联网验证：

- MCP SSE 握手、初始化、`tools/list` 均成功，发现 6 个搜索工具。
- 分别调用百度、搜狗、夸克和 Pro，均收到响应；不同引擎的相关性和日期质量存在差异。
- 使用生产模型配置和 `AiChat` 接口验证流式天气查询、同会话“使用工具进行查询”追问及同步查询。
  修复后均实际执行 MCP 搜索，日期使用 `2026-11-24`；未再出现工具结果清洗丢失的警告。

这些验证证明消息传递和工具执行链路正常，不代表搜索摘要就是气象站实时观测。
上游搜索结果本身可能陈旧或相互矛盾；若产品要求当前实测温度，应另外接入有观测时间、地点标识的专用气象数据源。

## Git 与待验收事项

- 此目录原先没有 Git 仓库；已建立 `main` 基线提交 `459c573`，再切换修复侧分支。
- 本地带密钥的 `application*.yaml`、构建结果和 Python 虚拟环境均已排除，现有本地配置继续保留。
- 根目录 `AGENTS.md` 固化后续“侧分支修改、测试、提交，验证通过再以非快进合并进入 main”的工作流。
- 当前暂不合入 `main`：尚未在完整的前端、Redis、PgVector 和 RAG 环境中验收截图对应的会话链路。
  当前 `EmbeddingStoreConfig` 启动配置含 `dropTableFirst(true)`，直接执行原有 `@SpringBootTest`
  或启动应用可能重建向量表，因此本次未执行该操作，也未修改数据库。
- 完整验收应在独立测试库或确认保留数据的启动配置下进行，检查新会话及已有会话的天气查询和追问，
  核对执行日志、搜索目标日期和原始摘要，再合并侧分支。
- 当前未配置远程仓库，因此 Git 提交保存在本地，未推送远程。
