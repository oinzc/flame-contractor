# Android 应用内更新与多端 Cloudflare R2 分发部署指南

本文档说明如何配置 **Cloudflare R2 + 自有域名**，配合 GitHub Actions（`.github/workflows/release-android.yml`）实现 Android 正式签名 APK 与 `latest.json` 更新清单的自动同步发布，让国内用户无需代理即可在应用内完成检查更新、SHA-256 校验与一键安装。

> **架构要点**
> 1. **零出口流量费 + 国内直连**：通过自有域名（如 `dl.20190415.cloud`）对外提供 R2 静态下载，避免依赖 GitHub Releases 直连或受限的 `*.r2.dev` 测试域；
> 2. **发布顺序**：先上传并验证带版本号的安装包与校验和，再推广该平台的稳定清单。Docker 先在 GHCR 核验双架构 OCI index，再用同一 digest 更新 `:latest` 和 R2 清单。
> 3. **开源 Fork 友好**：R2 配置缺失时，GitHub Release 继续发布，清单下载地址回退到 GitHub，构建时注入的客户端更新源为空。

---

## 5 分钟部署步骤

### 第 1 步：创建 Cloudflare R2 存储桶

1. 登录 [Cloudflare Dashboard](https://dash.cloudflare.com/) → 左侧菜单 **R2 Object Storage** → 点击 **Create bucket**。
2. 填写存储桶名称（例如 `flame-contractor-releases`），Location 保持默认 **Automatic**（或选择 **Asia-Pacific (APAC)**），点击创建。
3. CI 会自动写入以下对象路径。稳定清单使用 `Cache-Control: no-cache, max-age=60`，带版本号的文件使用 `Cache-Control: public, max-age=31536000, immutable`。

| 平台 | 稳定清单 | 不可变产物 |
| --- | --- | --- |
| Android | `android/latest.json` | `android/releases/FlameContractor-<version>-android-universal-release.apk`、`android/releases/SHA256SUMS-android-<version>.txt` |
| Windows | `windows/latest.json` | `windows/releases/Flame.Contractor_<version>_x64-setup.exe`、`windows/releases/FlameContractor-<version>-windows-x64-portable.zip`、`windows/releases/SHA256SUMS-windows-<version>.txt` |
| Docker | `docker/latest.json` | 镜像保存在 GHCR，清单记录双架构 OCI index 的 digest |

### 第 2 步：绑定自有域名（例如 `dl.20190415.cloud`）

> 请勿使用 R2 默认的 `*.r2.dev` 公开地址（官方明确标注仅限开发调试、存在限速且部分地区不稳定）。

1. 确保你的主域名（如 `20190415.cloud`）已托管在 Cloudflare DNS。
2. 进入刚创建的 R2 存储桶 → **Settings** → **Public access** → **Custom Domains** → 点击 **Connect Domain**。
3. 输入子域名（例如 `dl.20190415.cloud`），按提示确认后 Cloudflare 会自动创建 DNS 记录并签发 HTTPS 证书（通常 1–2 分钟内变为 **Active**）。
4. 保持默认的 `r2.dev` 子域名为禁用状态即可，仅通过自有 HTTPS 域名对外提供访问。

### 第 3 步：创建仅限该桶的 R2 API Token（最小权限）

1. 在 Cloudflare Dashboard → **R2 Object Storage** 右侧点击 **Manage R2 API Tokens** → **Create API token**。
2. 按以下最小权限配置：
   - **Token name**：如 `flame-contractor-android-release`
   - **Permissions**：选择 **Object Read & Write**（仅需对象读写，不要给 Admin 权限）
   - **Specify bucket(s)**：选择 **Apply to specific buckets only** → 仅勾选 `flame-contractor-releases`
   - **TTL**：按团队轮换周期设置（或 Forever）
3. 创建后立刻保存页面显示的以下 3 项凭据（Secret 仅展示一次），同时在 R2 概览页复制你的 **Account ID**：
   - `Account ID`（32 位十六进制字符串，用于拼装 `https://<Account ID>.r2.cloudflarestorage.com`）
   - `Access Key ID`
   - `Secret Access Key`

### 第 4 步：配置 GitHub Repository Variables 与 Secrets

打开 GitHub 仓库 → **Settings → Secrets and variables → Actions**，分别配置以下变量与密钥：

#### 1. Repository Variables（`Variables` 标签页）

| 变量名 | 必填 | 示例值 | 说明 |
| --- | --- | --- | --- |
| `FLAME_UPDATE_BASE_URL` | 启用 R2 时必填 | `https://dl.20190415.cloud` | R2 自有 HTTPS 域名根地址。CI 从该地址推导各平台的清单和文件 URL。 |
| `FLAME_UPDATE_MIN_VERSION_CODE` | 可选 | `0` | 自动发版时写入 `latest.json` 的 `minVersionCode`，常规发版留空即可（默认 `0`）。 |

#### 2. Repository Secrets（`Secrets` 标签页）

| Secret 名 | 说明 |
| --- | --- |
| `CF_R2_ACCOUNT_ID` | 第 3 步记录的 Cloudflare Account ID |
| `CF_R2_ACCESS_KEY_ID` | 第 3 步创建的仅限单桶 R2 Access Key ID |
| `CF_R2_SECRET_ACCESS_KEY` | 第 3 步创建的仅限单桶 R2 Secret Access Key |
| `CF_R2_BUCKET` | 第 1 步创建的存储桶名称（如 `flame-contractor-releases`） |

> **未配置时的回退行为**
> - 三个工作流共用 `R2_READY` 准入条件。4 个 `CF_R2_*` Secrets 与 `FLAME_UPDATE_BASE_URL` 全部非空时才启用 R2。
> - 任一项缺失时，Android 的 GitHub 附件 `latest.json` 和 Windows 的 `windows-latest.json` 均使用 GitHub Release 下载地址，客户端更新源留空。Docker 仍可发布正式版 `:latest`，推广前会检查仓库的正式 Tag。
> - 只有正式 `vX.Y.Z` 可推广稳定清单和 Docker `:latest`。预发布产物可通过 GitHub Pre-release 或 GHCR 预发布标签获取。

### 第 5 步：发版验证与本地联调

1. 推送符合 SemVer 的正式 Tag（例如 `v0.6.1`）并确认 `Build Android Standalone APK` 工作流全部绿灯。
2. 线上冒烟校验：
   ```bash
   # 检查 latest.json 内容与缓存头
   curl -fsSL https://dl.20190415.cloud/android/latest.json
   curl -fsSI https://dl.20190415.cloud/android/latest.json

   # 检查对应版本 APK 可达性与 Content-Type / immutable 缓存头
   curl -fsSI https://dl.20190415.cloud/android/releases/FlameContractor-0.6.1-android-universal-release.apk
   ```
3. 本地 Android 构建联调：在 `android/local.properties`（已 gitignore）追加：
   ```properties
   update.manifest.url=https://dl.20190415.cloud/android/latest.json
   ```
   或在执行 Gradle 时通过 `-PupdateManifestUrl=https://dl.20190415.cloud/android/latest.json` / 环境变量 `FLAME_UPDATE_MANIFEST_URL` 注入。

---

## 不可变产物与稳定指针

- Android 和 Windows 在上传前对对象执行 HEAD 并核对 `x-amz-meta-sha256`。早期没有元数据的对象通过 R2 源站读取实际内容并计算 SHA-256。哈希相同则跳过上传，哈希冲突则发版失败，新产物需使用新版本号。
- 对缺失对象使用 `If-None-Match: *` 创建并写入 SHA-256 元数据，再用 HEAD 核验字节数和摘要。全部文件就绪后才读取现行清单并执行 `--check-promotion`。
- 各平台稳定推广作业使用独立的 GitHub Actions 并发组。旧 Tag 重跑时保留较新的指针。覆盖前同时检查清单 ETag，避免覆盖读取后被运维热改的内容。若 ETag 已变化，重跑推广作业读取最新状态。
- Docker 比较 R2 清单（启用 R2 时）和仓库最高正式 Tag。推广通过后为已验证的 OCI index digest 打 `:latest`，再以同一 digest 写入 R2。镜像打标成功而 R2 写入失败时，重跑推广作业即可补齐。

---

## 确定性 `versionCode` 规则

正式 Tag 发版（`refs/tags/v*`）由 `scripts/android_release_manifest.py --compute-version-code` 按以下公式确定性生成整型 `versionCode`：

```text
versionCode = major * 10000 + minor * 100 + patch
```

- 约束：`0 <= major <= 200000`、`0 <= minor < 100`、`0 <= patch < 100`，且结果严格 `> 0`。
- 示例：`0.6.1` → `601`、`0.6.2` → `602`、`1.2.3` → `10203`（严格大于早期 `v0.6.0` 使用 `github.run_number` 产出的 `3`）。
- 手动 `workflow_dispatch` 非 Tag 调试构建仍保留 `github.run_number`，不会与正式发布混淆。

---

## `latest.json` 字段协议

客户端与发版脚本严格遵循以下 Schema（UTF-8 JSON，`Content-Type: application/json; charset=utf-8`）：

```json
{
  "schemaVersion": 1,
  "platform": "android",
  "versionName": "0.6.1",
  "versionCode": 601,
  "minVersionCode": 0,
  "publishedAt": "2026-11-26T00:00:00Z",
  "fileSize": 18234567,
  "sha256": "<64位小写hex>",
  "downloadUrl": "https://dl.20190415.cloud/android/releases/FlameContractor-0.6.1-android-universal-release.apk",
  "releasePageUrl": "https://github.com/oinzc/flame-contractor/releases/tag/v0.6.1",
  "changelog": "更新说明"
}
```

| 字段 | 类型 | 必填 | 说明与校验规则 |
| --- | --- | --- | --- |
| `schemaVersion` | integer | 是 | 协议版本号，当前固定为 `1`。 |
| `platform` | string | 是 | 固定为 `"android"`，防止跨端清单误读。 |
| `versionName` | string | 是 | 严格 SemVer（不含前导 `v`，如 `"0.6.1"`）。 |
| `versionCode` | integer | 是 | 确定性正整数版本码（如 `601`）。客户端要求 `remote.versionCode > currentVersionCode` 且 SemVer 不降级才判为有新版本。 |
| `minVersionCode` | integer | 是 | 最低要求版本码，默认 `0`（不强更）；必须满足 `0 <= minVersionCode <= versionCode`。 |
| `publishedAt` | string | 是 | UTC ISO-8601 时间戳（`YYYY-MM-DDTHH:MM:SSZ`）。 |
| `fileSize` | integer | 是 | 签名 APK 精确字节数（> 0），供下载进度展示与上限校验。 |
| `sha256` | string | 是 | 签名 APK 的 64 位小写十六进制 SHA-256 摘要；客户端下载完成后强制比对，不一致立即拦截安装并删除缓存包。 |
| `downloadUrl` | string | 是 | APK 下载地址，强制要求 `https://` 且不得包含空白或换行字符。 |
| `releasePageUrl` | string | 否 | 对应 GitHub Release 详情页 `https://` 地址（允许为空字符串 `""`）。 |
| `changelog` | string | 是 | 面向用户的更新说明文本（优先取 GitHub Release 正文，为空时回退至上一 Tag 至今的精简提交摘要）。 |

---

## `minVersionCode` 紧急强提醒用法

客户端判定是否触发「不可忽略的强制更新提醒」的条件为：

```text
isMandatory = isUpdateAvailable && minVersionCode > 0 && currentVersionCode < minVersionCode
```

适用场景：旧版本存在严重缺陷、安全问题或抖音协议变更导致续火失效，需要所有低于基线的客户端无视「忽略此版本」并持续强提醒升级。

### 操作方式 A：随紧急修复版一起发布（推荐）

1. 在 GitHub Repository Variables 中临时将 `FLAME_UPDATE_MIN_VERSION_CODE` 设为目标最低版本码（例如刚修复 `0.6.1` 的问题并发布 `v0.6.2`，则设为 `602`，要求所有 `< 602` 的旧端强制升级）。
2. 打 Tag 推送（如 `v0.6.2`）完成自动发版。
3. 确认线上 `latest.json` 生效后，可按下一版本的发布要求配置该变量。同版本重跑会保留 R2 与变量两者中的较高值。

### 操作方式 B：不重编 APK，直接热更新 R2 上的 `latest.json`

若修复版 `v0.6.2`（`versionCode=602`）已发布在 R2，仅需事后追加强提醒：

```bash
export CF_R2_ACCOUNT_ID="<CF_R2_ACCOUNT_ID>"
export CF_R2_BUCKET="<CF_R2_BUCKET>"
export AWS_ACCESS_KEY_ID="<CF_R2_ACCESS_KEY_ID>"
export AWS_SECRET_ACCESS_KEY="<CF_R2_SECRET_ACCESS_KEY>"
export AWS_DEFAULT_REGION="auto"
export AWS_REQUEST_CHECKSUM_CALCULATION="when_required"
export AWS_RESPONSE_CHECKSUM_VALIDATION="when_required"

# 1. 从 R2 源站读取现行清单及 ETag，并修改 minVersionCode。
python3 scripts/release_manifest.py --fetch-r2-manifest android/latest.json --output current.json
python3 -c '
import json, pathlib
data = json.loads(pathlib.Path("current.json").read_bytes())
data["minVersionCode"] = data["versionCode"]
pathlib.Path("latest.json").write_bytes((json.dumps(data, ensure_ascii=False, indent=2) + "\n").encode("utf-8"))
'

# 2. ETag 匹配时更新清单，并设置短缓存头。
python3 scripts/release_manifest.py --publish-r2-manifest android/latest.json \
  --manifest latest.json --existing-manifest current.json
```

> `minVersionCode` 必须在 `0..versionCode` 内。需要主动下调同版本强更阈值时，使用 `android_release_manifest.py --build-manifest --existing-manifest current.json --allow-lower-min-version`，并提供目标最低版本码和其余构建参数，再核对并上传清单。自动推广始终保留同版本较高阈值。

---

## 发版回滚步骤

由于每个版本的 APK 都按版本号独立存放于 `android/releases/FlameContractor-<version>-android-universal-release.apk`，回滚时**不需要删除旧 APK**，只需将 `android/latest.json` 回指上一个稳定版本即可在 60 秒内止损：

1. **获取上一稳定版本的 `latest.json`**（例如从 `v0.6.1` 回滚到 `v0.6.0`，或在本地基于上一稳定版 APK 重新生成）：
   ```bash
   # 方式 1：直接从上一稳定版 GitHub Release 下载当时归档的 latest.json
   gh release download v0.6.0 -p "latest.json" -O rollback-latest.json

   # 方式 2：若历史 Release 未附带 latest.json，可下载该版签名 APK 后离线重建
   python3 scripts/android_release_manifest.py --build-manifest \
     --apk FlameContractor-0.6.0-android-universal-release.apk \
     --version-name 0.6.0 \
     --version-code 600 \
     --base-url https://dl.20190415.cloud \
     --apk-object-key android/releases/FlameContractor-0.6.0-android-universal-release.apk \
     --release-page-url https://github.com/oinzc/flame-contractor/releases/tag/v0.6.0 \
     --changelog "回滚至稳定版本 0.6.0" \
     --min-version-code 0 \
     --output rollback-latest.json
   ```
2. **核验目标 APK 在 R2 上可正常下载**（返回 `HTTP 200` 且大小与 `rollback-latest.json` 一致）：
   ```bash
   curl -fsSI "$(python3 -c 'import json; print(json.load(open("rollback-latest.json"))["downloadUrl"])')"
   ```
   若 R2 中缺少该稳定版 APK，先设置下方的 R2 环境变量，再运行 `python3 scripts/release_manifest.py --check-immutable-sha --r2-key <对象路径> --artifact <APK路径> --content-type application/vnd.android.package-archive` 创建并校验对象。
3. **读取现行清单并显式批准回拨，然后更新 `android/latest.json`**：
   ```bash
   export AWS_ACCESS_KEY_ID="<CF_R2_ACCESS_KEY_ID>"
   export AWS_SECRET_ACCESS_KEY="<CF_R2_SECRET_ACCESS_KEY>"
   export AWS_DEFAULT_REGION="auto"
   export AWS_REQUEST_CHECKSUM_CALCULATION="when_required"
   export AWS_RESPONSE_CHECKSUM_VALIDATION="when_required"

   export CF_R2_ACCOUNT_ID="<CF_R2_ACCOUNT_ID>"
   export CF_R2_BUCKET="<CF_R2_BUCKET>"
   python3 scripts/release_manifest.py --fetch-r2-manifest android/latest.json --output current.json
   python3 scripts/release_manifest.py --check-promotion --version-name 0.6.0 \
     --existing-manifest current.json --allow-rollback
   python3 scripts/release_manifest.py --publish-r2-manifest android/latest.json \
     --manifest rollback-latest.json --existing-manifest current.json
   ```
4. **立即清缓存与收尾**：
   - 如需不等 60 秒 TTL，在 Cloudflare Dashboard → 对应域名 → **Caching → Configuration → Purge Cache → Custom Purge**，刷新 `https://dl.20190415.cloud/android/latest.json`。
   - 用 `curl -fsSL https://dl.20190415.cloud/android/latest.json` 确认已指向稳定版本。
   - 在 GitHub Releases 中将问题版本标注为撤回/Pre-release；由于 Android 系统不允许直接覆盖降级安装，已升级到问题版本的用户需等待发布**更高语义版本号**（如 `v0.6.2`）的修复版推送升级，或手动卸载后安装稳定版。
