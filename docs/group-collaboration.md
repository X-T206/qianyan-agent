# 千言群组协作

## 入口与使用

启动当前项目后访问 `/api/front/groups.html`；原个人助手页面左侧也提供“群组协作空间”入口。
使用注册页面创建群组账号，密码至少 8 位。登录状态由 HttpOnly、SameSite=Strict Cookie 和 Redis 会话共同维护。
原个人助手的本地随机用户 ID 不会自动转换成群组身份。

1. 创建群组，复制邀请码给其他成员，或输入邀请码加入群组。
2. 普通文字消息只触发群消息持久化和实时推送；输入 `@千言` 才触发机器人。
3. “总结未读”默认使用自己的阅读位置作为起点，可以修改消息序号范围。结果仅请求者可见。
4. “提取待办”默认处理最近 100 条消息，生成草稿；编辑标题、负责人、截止时间后勾选确认，才会创建正式待办。
5. 点击右上角“群资料与待办”打开工作台，查看成员、公告、任务、待办和文件。
6. 上传 TXT、MD、PDF 或 DOCX，待状态变为“可检索”后搜索内容，或 `@千言` 提问。PDF 引用附带实际页码，DOCX/TXT/MD 不生成虚构页码。
7. 点击回答、摘要或待办中的来源按钮查看原消息或文件片段。

群主可编辑名称、公告和机器人开关，更新邀请码、移除成员、转让群主身份。
群主需要先转让身份才能退出。普通成员可退出，也可管理自己上传的文件。

## 数据与运行配置

| 数据 | 存储 |
| --- | --- |
| 账号、群组、成员、消息、已读游标、AI 任务、待办和文件记录 | PostgreSQL，`ic_group_*` 表 |
| 群文件向量 | 独立 `ic_group_file_embedding` 表 |
| 登录会话、操作频率计数 | Redis，`group:session:*`、`group:rate:*` 前缀 |
| 群机器人短期记忆 | 现有 RedisChatMemoryStore，以群 ID 和文件版本范围隔离 |
| 上传原文件 | `group.files-path` 目录，服务端生成文件名 |
| 个人知识库启动增量记录 | `ic_rag_document_version` 表 |

群组数据库默认复用现有 `pgvector.host/port/database/user/password`。
需要独立数据库时可配置 `group.jdbc-url`、`group.database-user`、`group.database-password`。
目标数据库须已安装 PgVector，应用账号需要创建表权限。

`db/group-schema.sql` 通过 `CREATE TABLE/INDEX IF NOT EXISTS` 增量创建首版群组结构，启动不删除既有表。
以后修改已发布的字段应添加显式迁移，不能依赖重新执行 CREATE TABLE 改变旧表结构。

其他选项见 `src/main/resources/application-group.example.yaml`：

- `group.files-path`：默认 `./data/group-files`，部署时应挂载持久卷。
- `group.embedding-dimension`：默认 1024，必须与实际嵌入模型一致；更换维度需要单独迁移向量表。
- `group.max-file-bytes`：默认 20MB；同时受 Spring multipart 配置限制。
- `group.max-document-chars`：默认最多提取 50 万字符，PDF 最多 200 页。扫描件暂不提供 OCR。
- `group.ai.max-messages`：默认单次最多 2000 条，超过时由用户缩小范围。
- `group.ai.timeout-seconds`：默认 120 秒；任务失败不会回滚已保存的普通群消息。
- `group.redis-database`：登录会话和限流 Redis 逻辑数据库，默认 0。

本地带凭据的 application 配置和上传数据均不提交 Git。
生产环境应使用 HTTPS，Servlet 收到安全请求时 Cookie 自动带 Secure；反向代理需正确配置可信转发头。

## 行为约定

### 消息、未读与实时事件

- 消息先写 PostgreSQL，再通过 SSE 通知客户端。每个群的 `seq` 在事务行锁内分配，保证唯一递增。
- `clientRequestId` 对同一发送者、群组幂等；重试同一请求不会创建重复消息或重复机器人任务。
- 群成员独立保存 `last_read_seq`，更新只能前进。自己的消息不计入自己的未读数。
- 加入群组时已读位置从当前最新消息开始；首版加入后可以查看该群既往历史消息。
- 页面从未读位置附近分页加载，进入视口的消息才推进阅读游标；后台标签页和打开对话框时暂停自动已读。
- 摘要范围创建时固定。生成期间的新消息不混入结果，生成摘要不会自动推进游标。
- SSE 连接定期重连，断线期间的消息按 `seq` 补拉；私人任务完成情况可通过任务列表恢复。

### 机器人与待办

- 群内提问的最终回复对成员可见；摘要和待办草稿仅任务发起者可查询和接收事件。
- 群机器人只注册绑定当前群身份的查询工具；模型没有选择其他群 ID 的参数，也没有发邮件或写入个人知识库的工具。
- 明确要求“联网”“搜索网页”时才向本次群提问提供 MCP 联网工具；普通群内问答优先本群资料。
- 群文件版本范围变化时使用新的 Redis 对话记忆键，避免删除或更新后的旧文件结果继续留在模型记忆中。
- 模型输出的待办来源、负责人和时间均经后端检查；无法确定的信息保留空值。
- 确认草稿时从服务器原始草稿恢复来源，不相信客户端传回的来源 ID；重复确认返回已有任务。
- 待办状态：`PENDING`、`IN_PROGRESS`、`COMPLETED`、`CANCELLED`。创建者、负责人或群主可以编辑。
- 应用重启后，未完成 AI 任务标记失败并提供重试，不伪装成已完成。

### 群文件

- 文件先保存为服务端生成的随机文件名，再异步解析和批量向量化；处理状态可见。
- 查询在向量层带强制群 ID 和有效文件 ID 过滤，返回前再次核对有效状态和版本。
- 更新文件沿用文件 ID，递增版本；替换期间旧向量不参与查询，新索引就绪后可检索。
- 删除后立即从可访问文件集合移除，下载和搜索即刻失效；后台清理原文件和向量，重启时继续处理未清理记录。
- 解析/索引失败可重试，失败文件不参与搜索。上传者或群主可更新、重试和删除。
- 当前个人 RAG 关闭了 `dropTableFirst`，按文档路径及内容哈希跳过未变化文档；已标记文档更新时只重建自己的片段。
  旧版本未带 `rag_document_id` 的历史片段保留，不在启动时全表清空；已有库首次迁移的旧重复片段需另行整理。
- 群机器人支持通过只读 Filesystem MCP 按行阅读和比较群文件，来源包含版本与行号；安装、配置和边界见
  [群文件 MCP 阅读与比较](group-filesystem-mcp.md)。

## 验证

不连接外部服务的回归：

```powershell
mvn test "-Dtest=Group*Test,PasswordHasherTest,DashScopeToolMessagesTest,McpToolConfigTest,McpSearchToolExecutorTest,WeatherPromptTest"
node --check src/main/resources/front/groups.js
```

2026-11-24 验收结果：46 项 JUnit 回归全部通过。
覆盖身份会话、密码、跨群访问、序号并发、重复消息、未读游标、摘要快照、私人任务、机器人停用、
PDF 页码、DOCX 表格、文档限制、文件版本和删除、草稿来源与重复确认、异步监控上下文、增量 RAG 及原有 MCP 修复。

独立端到端脚本：

```powershell
python src/test/python/group_http_smoke.py --base http://localhost:10012/api
python src/test/python/group_persistence_smoke.py prepare --base http://localhost:10012/api
# 重启该测试实例，保持测试库、Redis 和文件目录不变
python src/test/python/group_persistence_smoke.py verify --base http://localhost:10012/api
```

这些脚本会创建测试账号、群组、消息和文件，并执行删除/移除/登出断言，仅针对独立测试环境运行。
本次使用独立 PostgreSQL/PgVector（本机 54329 端口）及 Redis（本机 16380 端口），未修改原业务数据库。
HTTP/SSE 验收分别在确定性测试模型及真实千问、真实嵌入模型上通过。
生产入口也已在隔离配置下完成启动和服务重启持久化验证。

浏览器验收覆盖登录、真实消息展示、@机器人、草稿确认、待办面板，以及 390px 手机视口无横向溢出。
`GroupTestApplication` 仅存在于测试源码中，使用显式 `@TestConfiguration`，不会被生产组件扫描或打包到应用中。
未运行默认配置直接连接本地业务库的原始 `contextLoads`；完整生产启动检查使用独立测试库和空个人知识目录。

## 首版范围

当前面向单应用实例、每群最多 100 位成员。消息和任务持久化，但 SSE 订阅与群机器人执行锁在进程内。
横向扩容前需增加跨实例事件通道和任务租约；本版不宣称支持多实例部署。

文件存储为本机目录；暂不提供语音、图片 OCR、文件在线编辑、定时通知、自动执行待办和高级管理后台。
模型结果仍需用户核对，尤其是相对截止时间和讨论中的意见分歧；待办保留了确认步骤和原消息依据。
