# 焰之契约者 · Flame Contractor 官网

独立部署于 `https://flame.20190415.cloud` 的官网静态展示与 GitHub Release 流式下载/元数据中转服务（基于 Vite + TypeScript + Cloudflare Workers Static Assets）。

## 目录结构

- `index.html` / `src/`：极简无重型框架依赖的前端源码（含无网格 WebGL 光学水波纹 `hero-water.ts` 与官方单色火焰点阵粒子 `hero-particles.ts`）
- `public/assets/`：全端真机 WebP/PNG 素材与品牌图标
- `worker/`：Cloudflare Worker（处理 `/api/release` 三层抗限流元数据接口与 `/download/:platform` 严格白名单流式下载）
- `tests/`：Node 内置测试集（Worker 路由/安全白名单/三级回退 + 前端反馈校验）
- `wrangler.jsonc`：Cloudflare Workers Static Assets 与 `flame.20190415.cloud` 自定义域名配置

## 本地开发与验证

```powershell
cd website
npm.cmd install
npm.cmd run cf-typegen   # 根据 wrangler.jsonc 生成 worker-configuration.d.ts
npm.cmd run test         # 运行 Worker 与前端单元测试
npm.cmd run build        # 类型检查 + Vite 生产打包到 dist/
npm.cmd run dev:worker   # 启动本地 Cloudflare Worker + Static Assets (127.0.0.1:8788)
```

需要同时调优前端热更新时，可一个终端运行 `npm.cmd run dev:worker`，另一个终端运行 `npm.cmd run dev`（`/api` 与 `/download` 已配置本地代理到 `8788`）。

## 部署到 Cloudflare Workers

```powershell
cd website
npx.cmd wrangler login   # 首次使用需在浏览器完成 Cloudflare OAuth 授权
npm.cmd run deploy       # 构建并用 wrangler deploy 发布到 flame.20190415.cloud
```

### 可选 Secret

默认无需配置任何 Secret（`/api/release` 具备 15 分钟边缘缓存与 `HEAD releases/latest` 302 Location 抗限流回退）。如需在高流量下持续显示实时 GitHub Star 数，可补充一个仅具公开只读权限的 Secret：

```powershell
npx.cmd wrangler secret put GITHUB_TOKEN
```
