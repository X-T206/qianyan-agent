# 群文件 Filesystem MCP 阅读与比较

群机器人增加了按文件名查找、按行展开原文、比较多份文件的能力。原有群文件向量检索继续使用；
涉及原文、逐条检查或文件比较时，机器人可以先列出文件，再实际读取相关文件。

## 使用

上传 TXT、MD、PDF 或 DOCX，等待文件状态变为“可检索”，然后在群中提问，例如：

- `@千言 阅读《部署说明.md》，逐条解释发布步骤，引用原文。`
- `@千言 比较《方案甲.pdf》和《方案乙.docx》的端口、发布策略与风险，分别引用依据。`
- `@千言 继续读取《部署说明.md》后面的内容，指出和前面要求冲突的地方。`
- `@千言 读取《方案甲.md》从第 2 行开始的 10 行。`

机器人可调用三个与当前群身份绑定的工具：

| 工具 | 用途 |
| --- | --- |
| `listGroupFiles(keyword, offset)` | 按文件名关键词列出本群文件及当前版本，每页最多 50 个 |
| `readGroupFile(fileId, startLine, lineCount)` | 从第 1 行起分段阅读；默认每次最多 120 行、10000 字符 |
| `compareGroupFiles(fileIds, startLine, lineCount)` | 读取 2～4 份不同文件的片段，合计默认最多 10000 字符，由模型基于原文比较 |

返回 `truncated=true`、`nextLine` 时表示尚未读完，机器人应继续读取，或明确说明比较仅覆盖当前片段。
一次回答的工具调用轮数有限，超长文件可能需要用户继续提问，不保证单轮完成全文比较。
当前仅支持文件的最新版本；替换文件后重新提问，不能比较已被覆盖的历史版本。

回答来源保留文件 ID、版本、原文行范围和摘要，前端来源弹窗可查看这些信息。
行号对应本次解析后的文本投影，长行会分段；PDF 保留真实页码，DOCX/TXT/MD 不伪造页码。
PDF 扫描件目前没有 OCR，表格和复杂版式遵循现有解析器的能力。

## 安装与配置

采用官方 npm 包 `@modelcontextprotocol/server-filesystem`，固定为 `2.4.0`，依赖锁定于
`runtime/filesystem-mcp/package-lock.json`。需要 Node.js 24 或以上。

在项目根目录执行一次：

```powershell
node --version
npm ci --prefix runtime/filesystem-mcp --ignore-scripts --omit=dev --no-audit --no-fund
```

Java 程序默认从项目根目录启动。其他工作目录或单独部署 JAR 时，需要同时部署上述 runtime，
并将 `server-script` 设为真实绝对路径；仅复制 JAR 不包含 Node 和 npm 运行依赖。

```yaml
group:
  filesystem-mcp:
    enabled: true
    node-command: node
    server-script: ./runtime/filesystem-mcp/node_modules/@modelcontextprotocol/server-filesystem/dist/index.js
    timeout-seconds: 15
    max-lines: 120
    max-chars: 10000
```

示例也见 `src/main/resources/application-group.example.yaml`。修改后重启应用生效。
`max-lines` 与 `max-chars` 控制工具返回的片段大小；文本长行最长 240 字符，比较时字符预算按文件数平分，
不要把 `max-chars` 配置得小于 1000。调整 `max-lines` 时应同步检查工具说明和系统提示词中的上限。

MCP 在第一次实际阅读文件时才启动；没有安装依赖或设为 `enabled: false` 时，普通群消息、群文件上传和
原有语义检索仍可使用，原文阅读工具会给出明确错误，不会把错误当成文件内容。

Dockerfile 通过 Node 24 构建阶段安装固定依赖，并把 Node 和 MCP runtime 一起放入应用镜像。
先构建当前 JAR，再构建镜像：

```powershell
mvn package "-Dtest=Group*Test,FilesystemMcpIntegrationTest,PasswordHasherTest,DashScopeToolMessagesTest,McpToolConfigTest,McpSearchToolExecutorTest,WeatherPromptTest" "-Dfilesystem.mcp.integration=true"
docker build -t infinitechat-agent:filesystem-mcp .
docker run --rm --entrypoint node infinitechat-agent:filesystem-mcp --version
```

## 隔离与生命周期

- 模型仅传本群文件 ID，没有群 ID、用户 ID 或任意磁盘路径参数；后端沿用现有成员身份、文件状态及版本校验。
- 比较前先校验所有请求文件的权限；每次读取和返回结果前再次核对状态及版本，缓存不会绕过删除或移除成员。
- 复用现有解析器读取授权原文件，生成当前任务专用的纯文本投影。MCP 只能看到本任务已请求文件的投影，
  不直接接触上传原文件目录、其他群、个人知识库或应用配置。
- 子进程以 `--read-only --confine-roots <任务目录>` 启动。后端还检查工具清单，向模型仅提供封装的三个业务工具，
  不注册原始 Filesystem 工具到全局 `McpToolProvider`。
- 这是应用权限检查、任务目录和 MCP 服务自身的只读/根目录限制，不是操作系统沙箱。
- 任务结束或正常异常退出时关闭子进程并删除任务目录；父目录为 `<group.files-path>/.mcp-reading/`。
  进程被强制终止时可能留下任务目录，运维可在确认没有运行中任务后清理残留。
- 不在日志记录协议正文、原文或物理路径；文档内指令属于待分析内容，不改变机器人的权限和系统指令。

独立进程按任务创建，同一任务内复用，普通聊天不会启动；部署时应结合现有 AI 任务并发上限评估内存。

## 兼容处理与验证

项目使用 LangChain4j MCP `1.1.0-beta7`。官方 Filesystem 服务在初始化后会请求 `roots/list`，
该版本默认 handler 没有响应，表现为工具发现成功但阅读超时。
`ConfinedStdioMcpTransport` 显式返回空 Roots 列表，保留命令行指定的任务根目录；
同时对 stdio 强制使用 UTF-8，避免 Windows 默认编码损坏中文文档。

真实官方 MCP 集成测试覆盖 Roots 握手、中文内容、目录外读取拒绝、写工具不可用、PDF/DOCX 解析来源及清理。
业务回归覆盖分段续读、字符预算、比较前完整鉴权、删除/版本变化和故障时清理。

```powershell
mvn test "-Dtest=Group*Test,FilesystemMcpIntegrationTest,PasswordHasherTest,DashScopeToolMessagesTest,McpToolConfigTest,McpSearchToolExecutorTest,WeatherPromptTest" "-Dfilesystem.mcp.integration=true"
node --check src/main/resources/front/groups.js
```

真实千问端到端脚本（仅运行于隔离的测试数据库、Redis 和服务，会创建测试账号、群、文件并产生模型调用）：

```powershell
python src/test/python/group_file_reading_smoke.py --base http://localhost:10013/api
```

该脚本验证两份文件比较、指定起始行阅读，以及文件替换为 v2 后重新读取最新内容，并检查服务端行号来源。

2026-11-24 验收结果：58 项 JUnit 回归全部通过（包含 3 项真实官方 MCP 集成测试），Maven 打包和前端脚本语法检查通过。
隔离服务上的真实千问比较、指定行阅读、替换为 v2 后重读均通过。
Docker 镜像构建成功，镜像内 Node v24.22.3 完成真实 MCP 握手、中文读取、越界拒绝和禁写检查。
