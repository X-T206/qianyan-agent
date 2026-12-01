# GitHub Pages 页面入口

2026-11-30 只读核验：

- `https://x-t206.github.io/qianyan-agent/` 返回 GitHub Pages 的 HTTP 404。
- `https://x-t206.github.io/qianyan-agent/src/main/resources/front/index.html` 返回 HTTP 200。
- 本机 `http://localhost:10010/api/front/index.html` 返回 HTTP 200。

当时静态页面已发布到源码目录，但仓库根目录缺少首页入口。随后新增的根目录 `index.html`
最初跳转到仓库中的静态个人页面。后端部署到腾讯云后，Pages 入口需要改为跳转正式服务。

## 页面打开与接口连通是两个检查

首次核验时，个人页面请求 `http://localhost:10010/api/streamChat`。
在开发者自己的电脑上，localhost 指向正在运行的本地后端；其他访问者的 localhost 指向他们自己的电脑。
2026-12-01 腾讯云部署改为同源 `../streamChat`，正式页面由后端提供；GitHub Pages 仍只适合作为静态页面入口，不能提供模型接口。

群页面通过 `new URL('../', location.href)` 计算接口根地址：

- Spring Boot 的 `/api/front/groups.html` 会正确请求 `/api/auth/...`、`/api/groups/...`。
- 若直接打开 GitHub Pages 源码目录内的群页面，注册请求会发到 GitHub Pages 下的
  `/qianyan-agent/src/main/resources/auth/register` 并返回 405；静态托管不提供这些后端接口。

现在 Pages 根入口跳转到 `https://www.qianyan-agent.asia/`；两个源码目录页面在
`x-t206.github.io/qianyan-agent/` 下打开时，也会立即跳转到腾讯云的同源页面。
注册和登录必须在 `https://www.qianyan-agent.asia/api/front/groups.html` 完成，
页面由腾讯云后端提供，并请求同域的 `/api/auth/...`。根域同样可用。
部署与验收记录见 [腾讯云部署说明](../deploy/tencent/README.md)。
Pages 源分支的提交推送到 GitHub 后，仍需等待 Pages 完成发布；本地提交不会直接更新线上页面。
如果只在本机使用，可直接打开后端提供的两个同源页面：

- `http://localhost:10010/api/front/index.html`
- `http://localhost:10010/api/front/groups.html`
