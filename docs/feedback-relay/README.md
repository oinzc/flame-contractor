# 应用内直连反馈中转服务部署指南（国内免魔法自动建 GitHub Issue）

本目录提供一个**零依赖单文件 Cloudflare Worker**（`cloudflare-worker.js`），用于接收来自 Android App、Windows 桌面端和 Web 控制台的应用内反馈表单，支持**纯文本、最多 3 张截图以及可选脱敏诊断日志**上传；完成校验、限流、图片魔数检测与托管以及敏感词兜底脱敏后，自动在 `oinzc/flame-contractor` 创建带 `in-app-feedback` 标签的 GitHub Issue。

> **为什么需要中转？**
> 1. 国内用户无需代理、无需注册/登录 GitHub 即可在应用内直接提交反馈与截图；
> 2. 使用专用 GitHub App 后，应用内反馈和用户追评由 `应用名[bot]` 发表。维护者在 GitHub 上的回复仍显示本人，历史内容保留原署名。私钥和反馈签名密钥只放在 Worker Secret 中。

---

## 部署步骤

### 第 1 步：为反馈创建私有 GitHub App

1. 打开 [New GitHub App](https://github.com/settings/apps/new?issues=write&public=false&webhook_active=false)，填入名称和项目主页。选择 **Only on this account**，关闭 Webhook 和安装时的用户授权。
2. 在 **Repository permissions** 中仅授予 **Issues → Read and write**，保留 GitHub 必需的 **Metadata → Read-only**。创建后记下 **Client ID**，点击 **Generate a private key**，将下载的 PEM 文件保存在仓库之外。
3. 在 **Install App → Install → Only select repositories** 中只选目标仓库。安装后从安装设置地址 `/settings/installations/<数字>` 取得安装 ID。Worker 每次仅申请这个仓库的 Issues 读写权限，在[安装令牌](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/authenticating-as-a-github-app-installation)到期前换新。
4. 维护者在仓库页面选择 **Watch → Custom → Issues → Apply**，在 [GitHub 通知设置](https://github.com/settings/notifications) 中为 **Participating, @mentions and custom** 启用 **Email**，保留评论邮件。无需开启 **Includes your own updates**。只使用个人令牌时，GitHub 会把用户反馈视为令牌持有者自己的操作。

### 第 2 步：部署到 Cloudflare Workers（免费额度：每日 10 万次请求）

**新建中转服务**

先将 `wrangler.toml` 中的 `name` 和 `GITHUB_REPO` 改为自己的 Worker 名称和仓库，取消注释并填入 `GITHUB_APP_CLIENT_ID` 与 `GITHUB_APP_INSTALLATION_ID`。使用 Node.js 和 Wrangler 的 PowerShell 示例：

```powershell
cd docs/feedback-relay
npx.cmd wrangler login
# 只在新建时生成独立密钥。更新已有部署时保留原值。
node -e "process.stdout.write(require('node:crypto').randomBytes(32).toString('base64url'))" | npx.cmd wrangler secret put THREAD_TOKEN_SECRET
# 将 GitHub 下载的私钥转换为 PKCS#8 PEM，通过管道交给 Wrangler
node -e "process.stdout.write(require('node:crypto').createPrivateKey(require('node:fs').readFileSync(process.argv[1])).export({format:'pem',type:'pkcs8'}))" "C:\secure\feedback.private-key.pem" | npx.cmd wrangler secret put GITHUB_APP_PRIVATE_KEY
npx.cmd wrangler deploy
```

也可以在 Cloudflare Dashboard 的 **Workers & Pages → 对应 Worker → Settings → Variables and Secrets** 中添加上述两个 ID 和两个 Secret，使用 `cloudflare-worker.js` 部署。私钥使用以 `-----BEGIN PRIVATE KEY-----` 开头的多行 PKCS#8 PEM。不要把私钥、短期安装令牌或签名密钥写进仓库、日志、安装包或前端环境变量。

**从个人令牌迁移已有服务**

- 先按反馈域名核对实际 Worker 名称、当前部署版本、仓库名和图片存储绑定。仓库中的 `wrangler.toml` 是新部署示例，直接套用可能部署到另一服务或丢失存储绑定。
- 原来已有 `THREAD_TOKEN_SECRET` 时原样保留。若旧服务只配置了 `GITHUB_TOKEN`，请生成新的独立 `THREAD_TOKEN_SECRET`，同时把原 `GITHUB_TOKEN` 作为 `LEGACY_THREAD_TOKEN_SEED` 保留用于验证旧反馈。Cloudflare [版本上传接口](https://developers.cloudflare.com/api/workers/legacy/scripts/versions/methods/create/) 支持在同一版本内继承并改名，绑定写作 `{"type":"inherit","old_name":"GITHUB_TOKEN","name":"LEGACY_THREAD_TOKEN_SEED"}`。使用 `bindings_inherit=strict` 并先确认最近上传的版本就是当前线上版本。
- 将代码、App 配置、签名密钥和原有存储绑定作为同一版本上传，核对绑定后再切换流量。不要用每小时更新的安装令牌签发反馈凭证。旧版仅有 `GITHUB_TOKEN` 的部署仍可运行。只要配置了任一 App 字段或历史验证密钥，配置不全或授权失败时就会停止提交，绝不会退回个人账号。
- 部署前运行 `node --test cloudflare-worker.test.mjs`。部署后检查 `/health` 和已有工单的 `GET /v1/feedback/<编号>?readonly=1`。前者只检查配置是否齐全，后者能验证实际授权和读取。用下一条真实反馈核对机器人署名和收件箱，不要向已有用户工单发送测试评论。

### 第 3 步：1 分钟绑定图片存储（支持反馈附图，可选）

> 未绑定图片存储时，**纯文本反馈仍可正常提交**；只有携带截图的请求才会返回 HTTP `503` 提示。推荐优先使用 Workers KV（零门槛免信用卡）。

#### 方案 A：绑定 Workers KV（推荐，免费且无需绑定信用卡）

1. **网页后台 1 分钟绑定**：
   - 打开 Cloudflare Dashboard → **Storage & Databases → Workers KV → Create**，新建命名空间（如 `flame-feedback-images`）。
   - 进入你的 Worker → **Settings → Bindings → Add → KV namespace**：
     - Variable name 填写 `FEEDBACK_IMAGES_KV`
     - KV namespace 选择刚创建的命名空间并保存部署。
2. **命令行方式**：
   ```bash
   npx wrangler kv namespace create FEEDBACK_IMAGES_KV
   ```
   将输出的 `id` 填入 `wrangler.toml` 中取消注释的 `FEEDBACK_IMAGES_KV` 配置块，然后重新 `npx wrangler deploy`。
3. KV 托管的截图自动设置 `180` 天过期（`expirationTtl: 15552000`），足够覆盖 Issue 排查周期。

#### 方案 B：绑定 Cloudflare R2（可选，适合永久存储与更大容量）

1. 若已开通 R2，可执行 `npx wrangler r2 bucket create flame-feedback-images`（或在 Dashboard → **R2 Object Storage** 创建 Bucket）。
2. 在 Worker 的 **Settings → Bindings → Add → R2 bucket** 绑定变量名 `FEEDBACK_IMAGES_R2`（或取消注释 `wrangler.toml` 中的 `[[r2_buckets]]`）。
3. **优先级与平滑迁移**：若同时绑定 `FEEDBACK_IMAGES_R2` 与 `FEEDBACK_IMAGES_KV`，新上传图片优先写入 **R2**；读取 `GET /v1/images/:filename` 时按 **R2 → KV** 顺序自动兜底，便于后续从 KV 无痛迁移至 R2。

### 第 4 步：绑定自有域名（确保中国大陆直连免魔法）

> 注意：Cloudflare 默认的 `*.workers.dev` 子域名在中国大陆部分网络下可能无法直连；绑定你自己的二级域名（例如 `feedback.yourdomain.com`）后即可国内稳定直连，同时 Issue 里的截图外链也会自动使用该域名。

1. 在 Cloudflare Worker 的 **Settings → Domains & Routes → Add → Custom Domain** 填入自定义域名（如 `feedback.yourdomain.com`）。
   - 如需通过反代或独立域名暴露图片链接，可在 Vars 中可选设置 `PUBLIC_BASE_URL = https://feedback.yourdomain.com`（未设置时默认使用当前请求的 `url.origin`）。
2. 浏览器访问 `https://feedback.yourdomain.com/health`，检查以下配置状态：
   ```json
   {
     "ok": true,
     "service": "flame-contractor-feedback-relay",
     "configured": true,
     "imageUploadSupported": true,
     "imageStorage": "kv",
     "diagnosticLogSupported": true,
     "contactPubliclyDropped": true,
     "twoWayFeedbackSupported": true
   }
   ```
   其中 `imageStorage` 取值为 `"r2"` / `"kv"` / `"none"`，`contactPubliclyDropped: true` 表示服务端已启用隐私加固策略，彻底丢弃任何客户端传入的 `contact` 字段，绝不写入公开 Issue；`twoWayFeedbackSupported: true` 表示已支持无账号双向讨论与未读同步。

### 第 5 步：一键注入到正式发版（Android APK + Windows 桌面端）

打开 GitHub 仓库 `oinzc/flame-contractor` → **Settings → Secrets and variables → Actions → Variables**，新增一个 Repository Variable：

- Name：`FLAME_FEEDBACK_ENDPOINT`
- Value：`https://feedback.yourdomain.com/v1/feedback`

配置完成后，后续每次打 Tag（如 `v0.5.0`）触发 GitHub Actions 发布构建时，**Android APK** 和 **Windows 桌面安装包**会自动将该地址打入客户端，无需修改任何代码。

### 本地联调验证

- **Android 本地构建**：在 `android/local.properties`（已 gitignore）追加一行：
  ```properties
  feedback.endpoint=https://feedback.yourdomain.com/v1/feedback
  ```
  或运行 Gradle 时传入 `-PfeedbackEndpoint=https://feedback.yourdomain.com/v1/feedback`。
- **Web / 桌面端本地构建**：在 `frontend/.env.local`（已 gitignore）写入：
  ```env
  VITE_FEEDBACK_ENDPOINT=https://feedback.yourdomain.com/v1/feedback
  ```

---

## 接口协议说明

### 1. 健康检查：`GET /health`（兼容 `GET /`）

```json
{
  "ok": true,
  "service": "flame-contractor-feedback-relay",
  "configured": true,
  "imageUploadSupported": true,
  "imageStorage": "r2",
  "diagnosticLogSupported": true,
  "contactPubliclyDropped": true,
  "twoWayFeedbackSupported": true
}
```

### 2. 提交反馈：`POST /v1/feedback`（兼容 `POST /`）

- `Content-Type: application/json`，总请求体上限 **4 MB**（超限返回 `413`）。
- 请求字段：
  ```json
  {
    "kind": "bug | feature | question",
    "title": "可选简短标题（≤100字）",
    "content": "必填详细描述（5–2000字）",
    "contact": "已废弃（仅为兼容旧版客户端保留，服务端静默丢弃，绝不写入公开 Issue）",
    "client": "android | desktop | web",
    "version": "v0.6.1",
    "environment": "脱敏运行环境摘要（可选）",
    "includeEnv": true,
    "website": "",
    "diagnosticLog": "可选脱敏诊断日志（≤16000字）",
    "images": [
      {
        "name": "screenshot.png",
        "mimeType": "image/png",
        "dataBase64": "纯 Base64 或 data:image/png;base64,..."
      }
    ]
  }
  ```
  - `contact` 字段仅为向后兼容旧版客户端（v0.5.0–v0.6.2）而容忍传入（不会返回 `400`），服务端会**彻底忽略并丢弃**，绝不再向公开 GitHub Issue 写入任何联系方式区块或内容。
  - `diagnosticLog` 为可选字符串字段（可省略、为 `null` 或为空字符串）：去除首尾空白后上限 **16,000** 字符（非字符串或超限均返回 HTTP `400`）。服务端会再次执行敏感信息脱敏，并将正文中的连续三个及以上反引号（`` ``` ``）转义为 `` ` ` ` `` 防止 Markdown 代码块逃逸，再以 `<details><summary>展开脱敏诊断日志（供排查定位）</summary>...</details>` 折叠插入「运行环境（已脱敏）」之后；未附带日志时不输出该折叠区块。
  - `images` 为可选字段（可省略或为空数组 `[]`）：最多 **3** 张，单张解码后体积不超过 **800 KB**，仅允许 **JPG / PNG / WebP**。
  - 若携带图片但服务端未绑定 `FEEDBACK_IMAGES_R2` 或 `FEEDBACK_IMAGES_KV`，返回 HTTP `503` 及中文错误提示；纯文本反馈不受影响。
- 成功响应（`201 Created`）：
  ```json
  {
    "ok": true,
    "issueNumber": 42,
    "issueUrl": "https://github.com/oinzc/flame-contractor/issues/42",
    "threadToken": "HMAC-SHA256-Base64URL",
    "createdAt": "2026-11-30T10:00:00Z",
    "imageCount": 1,
    "hasDiagnosticLog": true,
    "message": "反馈已提交（#42，含 1 张截图），感谢你的帮助！"
  }
  ```
  有附图时，生成的 GitHub Issue 正文会在「反馈内容」与「运行环境（已脱敏）」之间自动插入 `### 附图` 区块并嵌入 Markdown 图片外链；有脱敏诊断日志时，会在「运行环境（已脱敏）」之后以折叠 `<details>` 区块展示。客户端会保存 `threadToken` 用于后续查看讨论与追评。

### 3. 读取托管图片：`GET /v1/images/:filename`

- 文件名由服务端通过 `crypto.randomUUID()` 生成，仅严格匹配 `/^\/v1\/images\/([0-9a-f-]{36}\.(jpg|png|webp))$/i`。
- 命中返回 `200 OK` 及图片二进制流，未命中或非法路径返回 `404`。

### 4. 查看反馈详情与讨论：`GET /v1/feedback/:issueNumber`

- 携带 `X-Feedback-Token` 请求头（或 `?token=`）验签通过后返回原工单内容、附图与全部讨论评论；若仅传 `?readonly=1` 则允许只读查看（`canReply: false`）。
- 仅放行带 `in-app-feedback` 标签的非 PR Issue，并将评论自动归类为 `user`（我）/ `maintainer`（作者）/ `community`（社区）。

### 5. 提交追评：`POST /v1/feedback/:issueNumber/comments`

- 强制校验 `X-Feedback-Token`，支持 `2..2000` 字内容与最多 3 张截图（同样走魔数校验、脱敏与失败清理），已关闭或锁定 Issue 返回 `409`。

### 6. 批量同步未读状态：`POST /v1/feedback/sync`

- 传入最多 20 条 `{ issueNumber, threadToken }`，验签后返回各工单最新状态及 `latestOtherComment*`（不含用户自身追评，带 60 秒内存缓存保护 GitHub API 额度）。

---

## 安全策略

- **魔数校验（Magic Bytes）**：服务端忽略客户端声明的 `mimeType` 与文件名后缀，强制检查解码后文件头魔数（JPEG `FF D8 FF`、PNG `89 50 4E 47 0D 0A 1A 0A`、WebP `RIFF....WEBP`），拦截伪造 MIME、SVG/HTML 脚本或畸形 Base64。
- **防路径穿越与沙箱响应头**：图片路由仅放行 UUID + 白名单扩展名，并固定返回 `X-Content-Type-Options: nosniff`、`Content-Security-Policy: default-src 'none'; sandbox`、`Cross-Origin-Resource-Policy: cross-origin`、`Cache-Control: public, max-age=31536000, immutable` 及 CORS 头。
- **失败自动清理**：若 GitHub Issue 创建失败（上游返回非 2xx 或网络异常），Worker 会尽力（best-effort）删除本次已写入 R2/KV 的图片对象，避免孤立垃圾文件残留。
- **隐私加固与零联系方式落库**：服务端彻底忽略并丢弃 `contact` 字段（兼容旧版客户端不报 `400`），绝不向公开 Issue 输出任何联系方式区块。
- **脱敏、防注入与限流**：服务端对全部文本与 `diagnosticLog` 执行二次正则脱敏（Bark URL Key、`device_key=...`、Cookie、Bearer Token、GitHub Token、抖音 `sec_uid`、以及独立出现的中国大陆 11 位手机号自动打码为前 3 后 4 格式如 `138****5678`，同时避免误伤 13 位毫秒时间戳与长数字/十六进制 ID），对诊断日志连续反引号做防 Markdown 代码块逃逸处理，并保持按 IP 限流机制不变。
