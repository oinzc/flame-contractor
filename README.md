<div align="center">
  <img src="desktop/src-tauri/icons/icon.png" alt="焰之契约者品牌图标" width="112" height="112" />
  <h1>焰之契约者 · Flame Contractor</h1>
  <p><strong>你与它立下契约，每日以一言续之，焰不可熄。</strong></p>
  <p>
    本机优先的多端抖音「续火」工具：支持 <strong>Android 独立客户端</strong>、<strong>Windows 桌面端（安装/便携版）</strong> 与 <strong>Docker 多架构容器</strong>。<br />
    所有业务数据、登录态与浏览器 Profile 都留在你自己的设备上，没有云端账号，也没有第三方业务服务器。
  </p>
  <p>
    <a href="https://github.com/oinzc/flame-contractor/releases"><img src="https://img.shields.io/github/v/release/oinzc/flame-contractor?style=flat-square&color=f97316" alt="Release" /></a>
    <a href="https://github.com/oinzc/flame-contractor/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/oinzc/flame-contractor/ci.yml?branch=main&style=flat-square&label=CI" alt="CI" /></a>
    <a href="https://github.com/oinzc/flame-contractor/actions/workflows/ci-android.yml"><img src="https://img.shields.io/github/actions/workflow/status/oinzc/flame-contractor/ci-android.yml?branch=main&style=flat-square&label=Android%20CI" alt="Android CI" /></a>
    <a href="https://github.com/oinzc/flame-contractor/pkgs/container/flame-contractor"><img src="https://img.shields.io/github/actions/workflow/status/oinzc/flame-contractor/publish-ghcr.yml?branch=main&style=flat-square&label=GHCR" alt="GHCR" /></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/license-PolyForm_Noncommercial_1.0.0-orange.svg?style=flat-square" alt="License: PolyForm Noncommercial 1.0.0" /></a>
  </p>
  <p>
    <img src="https://img.shields.io/badge/Android-8.0%2B_Standalone-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 8.0+" />
    <img src="https://img.shields.io/badge/Windows-Setup_%26_Portable-0078D4?style=flat-square&logo=windows&logoColor=white" alt="Windows Setup & Portable" />
    <img src="https://img.shields.io/badge/Docker-amd64_%2F_arm64-2496ED?style=flat-square&logo=docker&logoColor=white" alt="Docker amd64/arm64" />
  </p>
  <p>
    <a href="#三端选型与获取">三端下载</a> ·
    <a href="#为什么做它与典型场景">使用场景</a> ·
    <a href="#界面一览">界面一览</a> ·
    <a href="#核心特性">核心特性</a> ·
    <a href="#安全边界与原理">安全边界</a> ·
    <a href="#快速开始">快速开始</a> ·
    <a href="#品牌设计与更新日志">品牌设计</a> ·
    <a href="CHANGELOG.md">更新日志</a>
  </p>
</div>

> [!NOTE]
> **适用范围：单人、少量好友、低频发送。** 本项目面向个人日常续火，不是群发系统，也不是营销或养号工具。

---

## 三端选型与获取

| 运行端 | 适用场景 | 分发产物 / 获取方式 | 核心特点 |
| :--- | :--- | :--- | :--- |
| **Android 独立客户端** | 手机 / 平板脱离电脑与服务器独立运行 | [GitHub Releases](https://github.com/oinzc/flame-contractor/releases/latest)：`FlameContractor-*-android-universal-release.apk`<br>（附 `SHA256SUMS-android.txt`、R2 免代理更新与可选 Wi-Fi 预下载） | 统一无框极简模式、3 套热力图样式 + 5 套自定义色盘、多账号安全并发与一键补发、5 款原生桌面小组件、手机/平板横竖屏自适应、`PackageInstaller` 闭环安装 |
| **Windows 桌面端** | 电脑日常开机自用、免装 Docker/Python/Node | [GitHub Releases](https://github.com/oinzc/flame-contractor/releases/latest)：`Flame.Contractor_*_x64-setup.exe`（安装版） / `FlameContractor-*-windows-x64-portable.zip`（便携版）<br>（附 `SHA256SUMS-windows.txt` 与 Ed25519 更新签名） | 免登随机握手令牌、复用本机 Edge/Chrome、系统托盘保活与新版提醒、Ed25519 验签原地安装、升级不丢同目录 `data/` |
| **Docker 多架构容器** | NAS / 云主机 / 家庭服务器 24 小时常驻 | `ghcr.io/oinzc/flame-contractor:latest`（仅指向正式版）<br>（同时支持 `linux/amd64` 与 `linux/arm64`） | 内置 Chromium 与定时调度、本地仅监听 `127.0.0.1`、支持 Bark 新版本低打扰提醒与 `.zip` 含图无损互迁 |

---

## 为什么做它与典型场景

平时有不少朋友与群聊需要维系抖音火花，每天打开 App 一个个点开对话框不仅繁琐，一忙起来还很容易漏掉导致断火。**焰之契约者** 就是为了解决这个真实痛点而开发——把繁琐、重复但需要长期保持的每日问候，交给可审计、可防错的本地自动化守护进程：

- **💻 场景一｜公司 / 家用电脑托盘静默运行（Windows 桌面版 / 本地 Docker）**：如果你平时上班有开着的公司电脑或家里常开的主机，安装 Windows 版（支持安装包或绿色便携 `.zip`）或跑一个本地 Docker 容器即可；设置好发送窗口后缩小到系统托盘，到点自动续火，不占用手机也不用手动盯着。
- **📱 场景二｜主力机或备用 Android 手机 / 平板（设置一次、熄屏放着即可）**：下载独立版 Android APK 后，跟着 7 步新手向导完成一次账号登录与权限放行（如关闭省电限制、小米 / HyperOS 放行自启动与后台弹出界面），日常就可以直接放在一边，**无需一直亮屏或把软件挂在前台**，系统会在设定时间自动唤醒并完成续火。
- **🐳 场景三｜NAS / 家庭服务器 24 小时托管**：在群晖、飞牛、Unraid 或云主机上通过 Docker Compose 常驻运行，Web 控制台随时查看执行回执与 30 天趋势；如果需要在电脑与手机之间切换主力设备，还能直接导出含自定义图片在内的 `.zip` 迁移包无缝接力。

---

## 界面一览

![控制台总览：单抖音号续火工作台、今日排程状态、待处理提醒与好友火花直展列表](docs/assets/screenshots/dashboard.png)

<sub>本文所有界面展示图均来自内置<a href="#进阶参考">只读演示实例</a>的虚构数据（日常号 · 晚风 / 小满 / 阿哲等），与任何真实账号或好友无关。</sub>

### Android 独立客户端与 5 款原生桌面小组件

![Android 独立客户端四屏实拍：默认极简模式、标准今日工作台、好友火花对账（浅色）、30 日趋势与审计](docs/assets/screenshots/android-app.png)

![Android 平板横屏双栏自适应实拍：极简模式黄金双栏与标准模式主从分栏工作台](docs/assets/screenshots/android-tablet.png)

- **统一无框极简模式 · 多形态热力图 & 自定义主题**：打开即见大号等宽今日计数、单行状态排班与无框微染热力图（未来日留白、点格 0px 跳动原地摘要）；在「设置 → 外观与主题」可自由切换 **无框草坪（`7×12` 周，默认）/ 多号丝带（14 天直切）/ 单行焰迹（`1×14` 留白）** 与 **5 套精选色盘**，底部直达「好友 / 模板 / 记录（90 天联动）」，横屏与平板自动切为居中对称无框双栏。
- 从 v0.12.7 起，在极简首页把圆形滑块**拖到最右边再松手**就能续火，松手前可以滑回取消。今天已有成功记录时，给所有人重发前还会再问一次。核对结果和取消排队仍可轻点操作。
- **滑杆上的文字居中，进度数字滚动时斜杠和总人数固定在原位。** 水波表示应用收到了滑动操作。只有本轮全部确认成功、今天要续火的人也都确认成功后，首页才会显示对勾。多个进度方块会依次亮起，最后轻震一下，动效和震动受系统设置影响。看到「待核对」时，请先查看抖音当天的聊天记录，别急着重发。
- **多账号安全并行执行 & 一键补发**：按设备内存自动 1/2 档位并发调度，内置 `MULTI_PROFILE` 隔离、重复 `selfUid` 自动串行降级、渲染进程崩溃冷却与熄屏定时单槽保护；支持顶栏无框实时状态方格、逐项取消排队与「一键全账号补发未完成」勾选预览。
- **7 步新手向导 & 熄屏定时唤醒**：逐项引导并实时检测权限（含小米 / HyperOS「自启动 `10008`」与「后台弹出界面 `10021`」），一次设置即可熄屏日常运行；原生支持跳转本机抖音确认登录、新版短信验证两步接管并极速回跳。
- **免代理自动更新、Wi-Fi 预下载与闭环秒装**：支持冷启动与后台 6 小时低频检查，可选开启「仅 Wi-Fi 静默预下载」在闲时自动完成 SHA-256 校验，点击更新通过 `PackageInstaller` Session 闭环安装并自动避让执行中与临近闹钟，升级后自动清理旧包并恢复全部定时续火。

![Android 5 款多尺寸原生桌面小组件实机渲染：2×2 进度圆环、4×1 极简状态条、4×2 圆环全景卡 / 7 日连胜卡 / 好友火花榜](docs/assets/screenshots/android-widgets.png)

- **5 款尺寸自由组合 & 4 种独立外观**：涵盖 `2×2` 进度圆环、`4×1` 极简状态条、`4×2` 圆环全景 / 7 日连胜 / 好友火花榜，零新增依赖原生绘制；可在设置中独立切换「跟随 App / 深色碳黑 / 浅色纯白 / 半透明深色玻璃」，支持好友首字隐私脱敏、防重复一键上桌与 60fps 旋转刷新回执。

### Windows 桌面端 / Web 控制台

<table>
  <tr>
    <td width="50%"><img src="docs/assets/screenshots/send-confirm.png" alt="今日群发预览抽屉"><br><b>今日群发预览抽屉</b>：发送前在右侧逐位核对今日队列、渲染文案与幂等/复核跳过原因，确认后才执行。</td>
    <td width="50%"><img src="docs/assets/screenshots/targets.png" alt="好友详情与规则抽屉"><br><b>好友详情与规则抽屉</b>：点击任意好友即可在右侧查看稳定平台身份、官方火花快照，绑定模板或单独设定发送时刻。</td>
  </tr>
  <tr>
    <td><img src="docs/assets/screenshots/scan-reconciliation.png" alt="会话扫描与对账抽屉"><br><b>扫描对账抽屉</b>：只读同步官方状态，按新会话 / 状态变化 / 无火花 / 未观察到 / 无变化五类归档并手动确认。</td>
    <td><img src="docs/assets/screenshots/jobs.png" alt="记录与统计"><br><b>记录与统计</b>：汇总近 30 日成功率与连续成功天数，结果无法确认的任务单独筛出，等你人工复核。</td>
  </tr>
  <tr>
    <td colspan="2"><img src="docs/assets/screenshots/accounts.png" alt="多账号切换、系统调度与深色主题"><br><b>多账号切换、系统调度与三态主题</b>：左上角秒切各自独立浏览器 Profile 的抖音账号（失效账号醒目标红并停发），支持浅色 / 深色 / 跟随系统无闪烁切换、24 小时结构化闹钟选时、「跳过今日抖音已亮火花」开关、Bark 内联配置、<code>.zip</code> 含图备份恢复与应用内 <code>Ctrl+V</code> 贴图反馈。</td>
  </tr>
</table>

---

## 核心特性

- **宁可不发，不可错发（发送安全与精准定位）**
  - **严格身份消歧**：好友按 `platform_user_id`、群聊按 `platform_conversation_id`（含多通道捕获校验），两类身份绝不混用。
  - **同日幂等 & 终态确认**：同一天同一好友按账号自然日最多累计 `+1`；到点抢租约真实发送并确认输入框清空且新气泡出现，结果存疑时记为「待人工复核 (`UNKNOWN_REQUIRES_REVIEW`)」并留存现场截图，**人工终裁前绝不自动重发**。
  - **官方火花只读对账**：完整识别全部 6 类抖音官方火花图标与今日亮/灰状态，绝不伪造或覆写本地 `streak_days`；三端均提供可选开关「定时跳过今日抖音已亮火花（默认关闭）」。
- **按账号管理续火和记录**
  - Android 在好友列表右侧直接开启或暂停单个好友的自动续火，点好友名称仍可打开详情。暂停会保留记录和累计天数。
  - Android 在「续火记录 → 批量清理」预览当前账号 30 天前已结束的记录与关联截图，右滑确认。按账号当地日期计算，恰好 30 天前的记录仍保留。当天、执行中、待重试和待人工复核的记录不会清理。
  - Windows 和 Web 在「记录与统计」切换本号或全部账号，近 30 日成功率、累计成功次数、连续成功天数、趋势和 CSV 导出一起切换。状态筛选只影响明细。累计成功按保留的全部成功记录计算，清理后会相应减少，不影响好友本地累计天数。
  - 打开「系统与调度」，Windows 选择「调度与桌面设置」，Web 选择「调度与外观」。在「账号自动续火」调整当前账号开关，选择时间段或每天固定时刻，滚动选时后点「保存账号排程」。切换账号会放弃未保存的更改。
- **极简上手与闹钟式调度**
  - **多账号 Profile 隔离**：一台设备管理多个抖音号，登录态、窗口时刻与通知完全隔离；扫码支持有头窗口、手机跳转与容器内「截图扫码」。
  - **24 小时闹钟式选时与大白话调度**：全端采用结构化滚轮 / 下拉选时（「时间段内自动发 / 每天固定时刻发」二选一 + 实时人话生效说明），彻底告别手输冒号格式错误；内置固定文案、星期轮换 LRU 文案池、去 EXIF 本地图片与抖音原生表情模板。
- **三端独立运行与无损 `.zip` 互迁**
  - 支持含去 EXIF 图片模板的标准 `.zip` 完整备份包与 `.json` 双向无损互迁（严格剥离登录 Cookie 与 Bark 密钥）。
  - Android 使用本机通知。Windows 和 Web 管理员可在「系统与调度」的「Bark 手机通知（iOS）」中单独开启或关闭异常与待复核提醒。此项默认开启，需配置地址才会推送。关闭后仍可发测试通知，不改变复核规则或其他通知设置。
- **可观测审计、免魔法反馈与原创品牌视觉**
  - 保留失败 / 待复核现场截图灯箱与 30 日趋势审计；内置零副作用页面结构体检与定位词热覆写。
  - 全端 1 步直达国内免代理带图反馈入口（Web/桌面支持 `Ctrl+V` 贴图与拖拽，Android 自动脱敏型号与 ROM 日志），无需登录 GitHub 即可提交 Issue；全端应用名称统一为「**焰之契约者**」，搭载全新原创角色品牌图标（[查看设计演进记录](docs/BRAND_ICON_DESIGN_LOG.md)）。

---

## 安全边界与原理

### 一次发送是怎样完成的

```mermaid
flowchart LR
    A([到点 / 手动触发]) --> B{今天已发过?}
    B -- 是 --> Z1[跳过]
    B -- 否 --> C[打开会话列表<br/>按平台身份精确定位]
    C -- 身份存疑 --> Z2[停止并标记<br/>身份存疑]
    C --> D[二次核对身份]
    D --> E[输入文案并发送]
    E --> F{终态确认:<br/>输入框清空且<br/>新气泡出现?}
    F -- 是 --> G([成功 · 火花 +1])
    F -- 无法确认 --> Z3[待人工复核<br/>当天不自动重发]
```

登录失效、网络不可用、页面结构变化也都会在发送前或发送中拦下，并通过 Bark 或系统通知推送提醒。

### 它不做什么

> [!CAUTION]
> - 不提供批量群发、自动加好友、自动回复、爬取他人资料。
> - 不做多账号养号、对抗平台风控或绕过验证码。
> - 不保证在平台改版后立即可用；选择器与页面结构变化时可能需要更新。
> - 不提供云托管；没有多租户、计费或远程访问。

---

## 快速开始

### 1. Android 独立客户端（手机 / 平板免电脑）

- **系统要求**：Android 8.0+（`minSdk 26`），并保持系统 **Android System WebView** 为较新版本。
- **安装使用**：
  1. 前往 [GitHub Releases](https://github.com/oinzc/flame-contractor/releases/latest) 下载 `FlameContractor-*-android-universal-release.apk`（支持通过同目录 `SHA256SUMS-android.txt` 核对完整性）。
  2. 首次启动跟随 **7 步向导**完成通知、精确闹钟、电池优化、自启动与后台弹出界面授权（最后一步默认推荐「极简模式」，之后可在顶部胶囊随点切换）。
  3. 点击一键跳转本机抖音确认登录，扫描导入好友后即可在「好友 / 模板 / 发送时间」完成配置；如需桌面状态卡片，在「设置 → 桌面小组件中心」一键防重复添加。
  4. **零打扰保活**：由 `AlarmManager` + 30 分钟 `WorkManager` 兜底拉起短时离屏 `dataSync` 服务，息屏状态下静默发火并自动释放，留存 7 天失败/待复核截图供灯箱核对。

<details>
<summary><b>展开：本地自行构建 Android APK（JDK 17 + Android SDK 35）</b></summary>

```bash
cd android
./gradlew verifySelectorBundleSync :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
# 调试 APK 输出在 android/app/build/outputs/apk/debug/app-debug.apk
# 也可构建未签名 Release APK：./gradlew :app:assembleRelease
```

</details>

### 2. Windows 桌面端（免 Docker，安装/便携双版本）

> **旧版启动几秒就退出，或下载更新时闪退？** v0.12.1 已修复。请从[官网 Windows 下载区](https://flame.20190415.cloud/#download-windows)直接下载新版。如果旧版仍在托盘，右键图标选择「彻底退出」。安装版选原目录安装，无需先卸载。便携版解压到新目录，把原来的 `data` 文件夹完整复制到新版程序旁再启动。确认账号和记录都在后再处理旧目录。

1. 在 [GitHub Releases](https://github.com/oinzc/flame-contractor/releases/latest) 按需选择：
   - **标准安装版**（`Flame.Contractor_*_x64-setup.exe`）：免管理员权限双击即装；
   - **绿色便携版**（`FlameContractor-*-windows-x64-portable.zip`）：解压到任意可写目录后双击 `Flame Contractor.exe` 即用，删目录即卸载。
   - 两个版本均附带 `SHA256SUMS-windows.txt`；首次运行如遇 Windows SmartScreen 提示，点「更多信息 → 仍要运行」。
2. 打开后自动单机免登（随机 64 位握手令牌保护 `127.0.0.1` 本地接口，优先复用本机 Edge / Chrome），按首屏引导完成「扫码 → 扫描对账 → 绑定模板与闹钟」。
3. 点击右上角 `×` 默认缩入系统托盘，继续后台续火。在「系统与调度 → 调度与桌面设置 → 桌面应用与运行环境」关闭「关闭窗口时最小化到系统托盘」后，点 `×` 会尝试安全退出。任务未结束时会提示并保持运行。完全退出后，这台电脑将停止自动续火。
4. 数据默认保存在软件同目录 `data/` 下，只读目录自动回退至 `%LOCALAPPDATA%\FlameContractor`。

> 电脑休眠或关机期间无法定时发送；需要 24 小时关电脑也续火的场景，推荐使用下方 Docker 部署。

<details>
<summary><b>展开：本地自行构建 Windows 安装包与便携版（Node 22 + Python 3.12 + Rust）</b></summary>

```powershell
cd frontend && npm ci && npm run build && cd ..
backend\.venv\Scripts\python.exe -m pip install -r backend\requirements-desktop.txt
backend\.venv\Scripts\python.exe scripts\build_desktop_backend.py
cd desktop && npm ci && npm run build
# NSIS 安装包输出在 desktop/src-tauri/target/release/bundle/nsis/
```

</details>

### 3. Docker（服务器 / NAS / 24 小时常驻）

官方预构建镜像 `ghcr.io/oinzc/flame-contractor:latest` 原生支持 `linux/amd64` 与 `linux/arm64`，内置 Chromium，宿主机无需安装浏览器。

1. 准备 `.env`（`FLAME_SECRET_KEY` 至少 32 位随机字符；Linux 请执行 `chown 10001:10001 .env && chmod 600 .env` 确保非 root 容器可读）：
   ```ini
   FLAME_SECRET_KEY=请替换为至少32位随机字符串
   FLAME_BARK_URL=
   ```
2. 准备 `compose.yaml`：
   ```yaml
   name: flame-contractor
   services:
     app:
       image: ghcr.io/oinzc/flame-contractor:latest
       init: true
       restart: unless-stopped
       stop_grace_period: 60s
       shm_size: 512mb
       ports:
         - "127.0.0.1:${FLAME_HOST_PORT:-8000}:8000"
       volumes:
         - data:/app/data
         - artifacts:/app/artifacts
         - type: bind
           source: ./.env
           target: /app/backend/.env
           read_only: true
           bind:
             create_host_path: false
       logging:
         driver: json-file
         options:
           max-size: "10m"
           max-file: "3"
   volumes:
     data:
     artifacts:
   ```
3. 启动并打开 <http://127.0.0.1:8000/> 创建管理员，通过「账号与扫码」截图扫码登录、扫描导入好友即可；升级与健康检查：
   ```bash
   docker compose up -d
   docker compose pull && docker compose up -d
   curl http://127.0.0.1:8000/health   # 期望 {"status":"ok","database":"ready",...}
   ```

<details>
<summary><b>展开：克隆源码本地 Docker 构建</b></summary>

```bash
git clone https://github.com/oinzc/flame-contractor.git
cd flame-contractor
cp .env.example .env
python -c "import secrets; print(secrets.token_urlsafe(32))"   # 填入 FLAME_SECRET_KEY
docker compose up -d --build
```

</details>

---

## 进阶参考

<details>
<summary><b>免账号只读演示实例（本地预览控制台界面）</b></summary>

不想登录抖音也不想开 Docker，可直接启动内置只读演示实例（数据独立存放在 `data/demo/`，禁用发送/扫描，除登录外写操作一律返回 403）：

```bash
cd frontend && npm ci && npm run build && cd ..
cd backend
python -m venv .venv
.venv/Scripts/python.exe -m pip install -r requirements-dev.txt   # Linux/macOS 用 .venv/bin/python
.venv/Scripts/python.exe scripts/demo_server.py
```

打开 <http://127.0.0.1:8010/>，使用 `demo` / `demo-password` 登录（加 `--reseed` 可重置演示数据）。

</details>

<details>
<summary><b>环境变量配置表（全部以 FLAME_ 开头）</b></summary>

Docker 部署写在同目录 `.env` 中（只留本机，已被 git 忽略）：

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `FLAME_SECRET_KEY` | 无（必填） | 会话签名密钥，至少 32 位；容器启动时会校验 |
| `FLAME_SERVE_FRONTEND` | `true`（镜像内） | 由后端直接托管前端静态文件 |
| `FLAME_BARK_URL` | 空 | 可选，Bark 推送地址 `https://api.day.app/<device_key>`；留空则不推送 |
| `FLAME_WINDOW_EXPIRY_POLICY` | `skip` | 错过发送时刻：`skip` 不再补发，`dispatch` 到点即发 |
| `FLAME_FIXED_TIME_GRACE_MINUTES` | `30` | 固定时刻的宽限期（分钟），`0` 表示不宽限 |
| `FLAME_AUTH_CHECK_TOLERANCE` | `2` | 连续多少次登录判定失败才标记失效 |
| `FLAME_LOGIN_CHECK_TIMEOUT` | `20` | 登录判定时等待会话列表出现的秒数 |
| `FLAME_SCAN_TIMEOUT_SECONDS` | `600` | 单次会话扫描的总预算，超时释放「扫描中」占用 |
| `FLAME_AUTO_SCAN_INTERVAL_HOURS` | `24` | 自动同步会话状态的初始周期（之后可在控制台调整） |
| `FLAME_SCHEDULED_ALWAYS_SEND` | `false` | 到点是否忽略当天已发送记录再发一次（首次初始化默认值） |
| `FLAME_HOST_PORT` | `8000` | Compose 映射到宿主机的端口（仅绑定 `127.0.0.1`） |

`FLAME_DATABASE_URL`、`FLAME_PROFILES_DIR`、`FLAME_ARTIFACTS_DIR` 一般无需改动，容器内默认落于 `/app/data` 与 `/app/artifacts`。

</details>

<details>
<summary><b>数据目录、命名卷与跨端无损备份说明</b></summary>

- **业务库与登录态**：Docker 下 SQLite 位于 `flame-contractor_data` 卷（`/app/data/flame-contractor.db`），登录态位于同卷 `profiles/`，截图位于 `flame-contractor_artifacts`；更新请使用 `docker compose down`，**切勿使用 `docker compose down -v`**。
- **三端互迁**：控制台「系统与调度 → 本地配置备份」与 Android「设置 → 数据备份与迁移」均支持导出/导入含去 EXIF 图片模板的标准 `.zip` 完整包与 `.json` 备份（均不含登录态与 Bark 密钥）。

</details>

<details>
<summary><b>本地开发、测试命令与仓库目录结构</b></summary>

准备正式版与核对三端产物可参考[发布流程](docs/releasing.md)，包括本地预检、并行跟踪构建、官网同步和只读验收。

```bash
# 后端开发与全量测试（无需真实浏览器）
cd backend
python -m venv .venv
.venv/Scripts/python.exe -m pip install -r requirements-dev.txt
.venv/Scripts/python.exe -m pytest -q

# 前端开发、领域单测与构建
cd frontend
npm ci
npm run dev      # http://localhost:5173，已代理 /api 与 /health
npm test         # node --test 领域纯函数单测
npm run build    # tsc --noEmit && vite build

# 发版与图标工具脚本测试（根目录）
python -m unittest discover -s scripts -p "test_*.py" -v
```

```text
backend/    FastAPI + SQLModel + SQLite + Alembic + asyncio 调度 + Playwright
frontend/   React + TypeScript + Vite 控制台
desktop/    Tauri v2 Windows 独立窗口桌面壳与 NSIS 打包配置
android/    Kotlin + Jetpack Compose + Room + 桌面模式 WebView 独立 Android 客户端
scripts/    全端版本同步、三端图标生成、Windows 便携包与校验和、Android 清单脚本
docs/       PRD、技术设计、API/Schema、Docker 部署、品牌图标演进记录与反馈中转脚本
```

</details>

<details>
<summary><b>常见问题（FAQ）</b></summary>

- **扫码后一直停在加载？** 抖音静态资源在国内 CDN，跨境网络会让登录页渲染很慢。优先在本机 Android / Windows 或国内 Docker 运行，不建议放在海外服务器。
- **安卓点「立即安装」没反应？** 用浏览器[从官网下载安卓安装包](https://flame.20190415.cloud/download/android)，打开文件后选「更新」或「安装」。直接覆盖安装，别先卸载或清除数据。以后可从「设置 → 应用版本与更新」检查更新。
- **安卓提交反馈后，怎么知道作者有没有回复？** 从 v0.12.5 起，只要本机还有未关闭的反馈，应用联网后会在后台每隔约 1 小时自动检查新回复并发送系统通知；重新打开应用时也会先检查一次，切回前台的检查间隔缩短到 3 分钟。有未读回复时，手机竖屏极简首页右上角设置按钮会亮起红点，首页也会显示「反馈有新回复 · 查看」提醒，点开或进入「设置 → 问题反馈与建议」都会默认直达「我的反馈」。
- **安卓显示成功，抖音里却找不到消息？** 请先在抖音核对当天的聊天记录，避免重复发送。打开「设置 → 应用版本与更新 → 立即检查更新」，升级到 v0.12.4 或更高版本。新版会连续检查本次新发的消息，结果不明时提示「待核对」，不会自动重发。
- **安卓发表情后提示「待核对」，该怎么办？** 先别重发。打开抖音，查看对应好友或群聊在这次续火时有没有自己发出的新表情，再回到应用首页逐条核对。只看火花有没有亮，无法判断这条消息是否发出。从 v0.12.8 起，即使新表情出现时较早的同款表情刚好移出画面，应用也会核对本次新消息，减少误报。结果不明时仍会提示「待核对」，不会自动重发。请在「设置 → 应用版本与更新」点「立即检查更新」。
- **升级后仍需排查？** 可在「设置 → 问题反馈与建议」附带近期脱敏诊断日志。从 v0.12.6 起，应用会按账号汇总 7 类线索。旧记录不会补写，诊断信息也不能证明对方已收到消息。从 v0.12.5 或更早版本升级时，应用会自动升级本地数据库，请勿用旧版应用直接打开升级后的数据库。
- **安卓补充反馈时需要切出去找截图？** 从 v0.12.4 起，打开「问题反馈与建议 → 我的反馈」，回到原来的反馈就能继续编辑。每条反馈的文字和已添加的截图分别保存在本机，提交成功后清空对应草稿。
- **安卓首页的「正在续火」按钮挡住了进度数字？** 从 v0.12.3 起，右侧水滴箭头收起后会完整显示进度，续火结束后箭头会重新出现。请在「设置 → 应用版本与更新」点「立即检查更新」，无需重新发送。
- **安卓显示聊天页还没加载好怎么办？** 从 v0.12.2 起，应用会在 10 分钟后自动检查。若仍未加载，下次检查间隔依次延长到 20 分钟、30 分钟、1 小时，之后每 3 小时一次。恢复后只处理当天还在发送时间内的任务，已成功和待复核的消息不会自动重发。若旧版已提示页面结构异常，请打开「设置 → 网页诊断与定位器维护 → 运行网页结构体检」。若明确提示登录失效或需要验证，请按提示重新登录或完成验证。
- **安卓找不到好友或群聊？** 从 v0.12.2 起，应用会用已保存的好友或群聊身份查找最新备注、昵称或群名。遇到同名或身份对不上时会停止本次发送。请先在抖音中设一个好区分的备注，再回到应用重新扫描好友。
- **电脑上的应用提示登录失效，但手机端正常？** 网页和手机的登录状态可能不同。请在应用中重新扫码，登录恢复后会继续自动调度。
- **凌晨没发出去？** 检查发送时刻是否落在账号窗口内，以及 `FLAME_FIXED_TIME_GRACE_MINUTES` 是否给足；服务端 `skip` 策略下错过时刻不会补发。Android 手机/平板请核对 7 项权限清单中的自启动、省电策略与无蜂窝平板的夜间 Wi-Fi 断网开关（如小米 / HyperOS「设置 → 省电与电池 → 更多电池功能 → 夜间休眠省电」）；自 `v0.11.2` 起，Android 端因设备纯断网错过的定时批次支持在当日联网恢复后自动补发。
- **能不能多台机器同时跑？** 不建议。同一账号的浏览器 Profile 不能被两个进程同时使用。

</details>

---

## 品牌设计与更新日志

- **全新原创品牌图标**：经过 16 步解耦组件打磨与零漂移校验，定稿采用 **「朝阳琉璃宝石玫瑰窗（SG-F3）」**，已同步覆盖 Windows 桌面/托盘、Web 标签页与登录页、Android 自适应安全区图标 —— 完整过程与演进全景见 [品牌图标设计与演进记录](docs/BRAND_ICON_DESIGN_LOG.md)。
- **历史版本变更**：全部版本说明与跨版本细节见 [CHANGELOG.md](CHANGELOG.md)。

---

## 问题反馈与开源协作

欢迎所有想法、体验吐槽与功能建议——不管你平时用哪一端，都可以通过下面任一渠道告诉作者：

1. **软件内一键直连反馈（最推荐，免代理、免登录）**：Android 端点击顶栏右上角反馈图标（或「设置 → 反馈与建议」），桌面端与 Web 控制台点击侧边栏底部「反馈与建议」（支持拖拽与 `Ctrl+V` 贴图）。无需登录或配置 GitHub，即可附带最多 3 张自动去 EXIF 截图与脱敏环境摘要，直达作者仓库。
2. **新想法与产品讨论 → [GitHub Discussions](https://github.com/oinzc/flame-contractor/discussions)**：适合发散性脑暴、新平台支持探讨、使用技巧分享或「我想有某个模式/工作流」类长期话题。
3. **明确 Bug 与功能需求 → [GitHub Issues](https://github.com/oinzc/flame-contractor/issues/new/choose)**：内置「缺陷反馈 / 功能建议」表单模板；遇到发送识别异常或适配问题时，带上脱敏日志摘要或截图能最快帮你定位。
4. **代码贡献与自建反馈中转**：欢迎直接提 Pull Request，协作约定见 [CONTRIBUTING.md](CONTRIBUTING.md)；Fork 本仓库后如需独立接收反馈，可按 [docs/feedback-relay/README.md](docs/feedback-relay/README.md) 部署零依赖 Cloudflare Worker。

## 免责声明与许可协议（禁止商用）

本项目与抖音（字节跳动）无任何关联，未获其授权或认可。它通过浏览器自动化操作真实账号，**可能违反平台服务条款**，存在账号被限制的风险；请仅用于自己的账号与少量真实好友，不要用于骚扰、营销或批量操作。使用风险由你自行承担，作者不对账号损失、数据丢失或任何间接损失负责。

- **许可协议**：自本版本起，项目代码与发行产物采用 [PolyForm Noncommercial License 1.0.0](LICENSE) 发布——源码公开可审计，允许**个人学习、研究与非商业自用**；**未经作者书面授权，严禁任何形式的商业售卖、二次打包收费、换皮上架、收费代挂/代运营或商业产品集成**（历史已发旧版本除外；如需商业合作或定制授权请通过 GitHub 联系作者）。
- **官方防倒卖声明**：唯一官方免费发布渠道为 GitHub 仓库 `https://github.com/oinzc/flame-contractor`（及其 [Releases](https://github.com/oinzc/flame-contractor/releases) 与 GHCR 镜像）。如果你是在闲鱼、淘宝、拼多多或第三方群聊中花钱购得安装包或所谓“VIP/代搭版”，请**立即申请退款并核验软件真实来源**，谨防被植入木马或泄露抖音账号登录态。
