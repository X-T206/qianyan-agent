# GitHub Pages 页面入口

2026-11-30 只读核验：

- `https://x-t206.github.io/qianyan-agent/` 返回 GitHub Pages 的 HTTP 404。
- `https://x-t206.github.io/qianyan-agent/src/main/resources/front/index.html` 返回 HTTP 200。
- 本机 `http://localhost:10010/api/front/index.html` 返回 HTTP 200。

这说明静态页面已发布到源码目录，仓库根目录缺少首页入口。根目录新增的 `index.html`
跳转到现有前端页面，使用相对路径保留 `/qianyan-agent/` 项目名前缀，已有样式、图片和群页面的相对链接无需搬迁。
HTML 自动跳转及普通链接均指向同一份个人助手页面。

将修复提交发布到 GitHub Pages 当前使用的分支和根目录，等待 Pages 部署成功后，根地址即可进入助手。
本地 Git 提交不会自动更新远程；必须推送到 Pages 的源分支后才会触发对应发布。

## 页面打开与接口连通是两个检查

当前个人页面仍请求 `http://localhost:10010/api/streamChat`。
在开发者自己的电脑上，localhost 指向正在运行的本地后端；其他访问者的 localhost 指向他们自己的电脑。
HTTPS 页面调用本地 HTTP 服务还可能受到浏览器的本地网络权限或请求策略限制，页面加载成功不等于聊天已联通。

群页面通过 `new URL('../', location.href)` 计算接口根地址：

- Spring Boot 的 `/api/front/groups.html` 会正确请求 `/api/auth/...`、`/api/groups/...`。
- GitHub Pages 源码目录内的群页面会请求 GitHub Pages 下的 `/qianyan-agent/src/main/resources/...`，静态托管不提供这些后端接口。

本次修复仅补全已验证缺失的静态首页入口。完整公开访问需要提供可访问的 HTTPS 后端地址，
统一前端 API 地址，并设计群登录 Cookie、同源校验和跨域访问方式；不能只替换域名就声称群功能已部署成功。
如果只在本机使用，可直接打开后端提供的两个同源页面：

- `http://localhost:10010/api/front/index.html`
- `http://localhost:10010/api/front/groups.html`
