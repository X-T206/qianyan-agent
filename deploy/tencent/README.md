# 腾讯云全新部署

目标域名 `www.qianyan-agent.asia` 与 `qianyan-agent.asia`，服务器 `111.229.223.7`。本方案为全新数据环境，不迁移本地账号、消息、原文件或个人知识库。
正式运行系统为 Ubuntu 24.04 LTS。首次检查发现原系统为 CentOS 7，需由服务器所有者完成重装后再进行部署。

## 拓扑与配置

- Caddy 在 80/443 提供入口和自动 HTTPS，根地址跳转到 `/api/front/index.html`。
- 前端与所有业务接口由同一个 Spring Boot 服务提供，个人及群组请求均保持同源。
- Caddy 传递可信的协议/主机信息，Spring 使用 `server.forward-headers-strategy=framework`，使 HTTPS Cookie、Origin 检查正确工作。
- PostgreSQL/PgVector、Redis 和 Java 服务均不发布宿主机端口，仅在 Compose 网络内通信；应用管理与评测入口也不经公网代理开放。
- 数据保存在独立 Docker 卷中，重建应用容器不会清空账号、消息、文档或证书。不要执行 `docker compose down -v`。
- 2GB 主机的容器内存上限分别为应用 1024MB、PostgreSQL 384MB、Redis 128MB、Caddy 96MB；这是小规模运行配置，不是并发承载承诺。

`config/application.properties` 仅包含运行参数和环境变量占位符；真实凭据存于服务器 `.env`，不进入 Git 或镜像。
数据库密码和 Redis 密码应分别生成随机值，不复用本地数据服务密码。

## 构建

在项目根目录执行：

```powershell
mvn -Pcloud package "-Dtest=Group*Test,FilesystemMcpIntegrationTest,PasswordHasherTest,DashScopeToolMessagesTest,McpToolConfigTest,McpSearchToolExecutorTest,WeatherPromptTest" "-Dfilesystem.mcp.integration=true"
./deploy/tencent/prepare-bundle.ps1
```

`cloud` Maven profile 使用独立 `target/cloud` 输出，排除 `application*.yaml/yml/properties` 和 `docs/**`，
避免以前复制过的本地配置混入生产包。脚本检查实际 JAR 内容后，才创建 `target/tencent-bundle`。
普通本地构建与当前本地配置不受此 profile 影响。

部署目录布局：

```text
/opt/qianyan/
  compose.yaml
  Caddyfile
  postgres-init.sql
  .env                     # 服务器私密配置，chmod 600
  config/application.properties
  build/
    Dockerfile
    app.jar
    filesystem-mcp/package.json
    filesystem-mcp/package-lock.json
```

复制 `.env.example` 为部署目录中的 `.env` 并填写模型密钥、随机数据库密码、模型名以及可选邮件参数。
现有本地模型服务配置可以经授权迁入 `.env`，不要上传整个本地 application 文件。
应用镜像可在本机构建后导出、传输并加载，避免在 2GB 主机上执行 Maven；也可以在服务器构建仅含 JAR 的镜像。
预加载镜像时不必上传 `build/`，启动使用 `docker compose up -d --no-build`；配置和新数据卷仍按上述路径管理。

## 服务器安装与验证

先检查服务器 SSH 主机指纹，确认系统和已有业务，再以 root 或 sudo 运行 `bootstrap-ubuntu.sh`。
脚本通过 Ubuntu 已签名的软件源安装 `docker.io` 和 `docker-compose-v2`，支持腾讯云预置的 Ubuntu 镜像源；
不关闭 APT 签名校验，不使用未经校验的安装脚本。Docker 官方下载域名在该服务器曾连接重置，因此选用发行版维护的软件包。
它不会更改 SSH 认证方式或清空现有数据。

```bash
cd /opt/qianyan
chmod 600 .env
docker compose config -q
docker compose up -d --build
docker compose ps
```

先不改 DNS 时，可将 `.env` 中 `SITE_ADDRESS` 临时设为 `:80`，用服务器 HTTP 地址检查路由和容器健康。
这种检查不替代正式 HTTPS 验收，不要用临时 HTTP 入口提交真实密码。

确认域名备案及服务正常后，将 DNS 的 `www` 与根域 `@` 分别设置为指向服务器的 A 记录，移除 Vercel CNAME，
检查是否有冲突或旧的 AAAA 记录；公网 80、443 应可达，以便 Caddy 申请和续期证书。
将 `SITE_ADDRESS` 设为 `qianyan-agent.asia, www.qianyan-agent.asia` 并重建 Caddy（不连带重建应用）：

```bash
docker compose up -d --no-build --no-deps --force-recreate caddy
```

最终验收：根地址跳转、个人/群页面、HTTPS 注册登录的 Cookie、群消息与 SSE、待办、上传检索、MCP 原文阅读、
服务重启持久化。模型相关验收使用专用测试账号并产生正常模型调用，不能仅凭容器启动成功宣布上线完成。

## 更新与回滚

更新前保存当前镜像标签并备份数据库及文件卷；只更新应用镜像和本次配置，不重建或删除数据卷。
出现异常时恢复之前镜像标签并 `docker compose up -d app`。数据库结构发生变更时，需要额外考虑迁移的回滚方式。
初次部署没有旧版本可回滚时，保留日志、镜像与环境文件，停止故障应用排查，不清空数据来掩盖故障。

服务器只有 80/443 需要面向访客，22 用于 SSH 运维；该部署不依赖公开数据库、Redis或应用10010端口。
域名解析和腾讯云防火墙变更需在部署前后核验；更换系统后必须重新核对 SSH 主机指纹。

## 首次部署验证记录（2026-12-01）

- Ubuntu 24.04.4 LTS、2核2GB，Docker 29.1.3、Compose 2.40.3。部署采用本地预构建镜像，未迁移原数据。
- 云端 profile 构建的58项回归全部通过；实际JAR检查确认不含本地application配置或个人知识文档。
- 本地独立容器栈通过真实模型读取/比较/换版、带Origin的注册登录、SSE、摘要、待办、文件权限与重启消息保留。
- 腾讯云四个容器均正常，应用及数据服务健康；公网HTTP首页跳转与群页面可达。
- 腾讯云回环地址经Caddy的真实模型读取/比较/换版、注册登录、SSE、摘要、待办和文件版本/删除权限验证通过。
- 部署专用SSH私钥保存在操作者的 `.ssh/qianyan_deploy_ed25519`，不在仓库；不需要向聊天提供服务器密码。
- 根域与www权威DNS已指向腾讯云，两域名均获Let's Encrypt证书；公网HTTPS页面返回200，首页跳转到同域应用页面。
- 正式www域名的HTTPS注册/登录/登出通过；Cookie的Secure、HttpOnly、SameSite=Strict和/api范围均核验通过。
- 正式HTTPS的Origin校验、SSE、摘要、待办、文件检索与权限流程通过；个人千问流式回复及同域前端资源通过。
- 云端应用重启后的账号、成员、消息、原文件和向量检索保留验证通过。测试产生的账号和示例文件是验收数据，不是本地数据迁移。
- Caddy自动维护证书；内部数据库、Redis和应用端口不映射到宿主机，公网监控入口返回404。
- 正式HTTPS重启后的登录、Secure Cookie及消息保留复核通过；公开验收脚本使用的固定测试密码已替换为随机不可复用值，未操作真实用户账号。
