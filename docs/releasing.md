# 三端正式版发布

下列命令在仓库根目录运行。以 `v1.2.3` 为例，实际操作时使用本次正式标签。需要 Python 3.12、Node.js 22、npm 和已登录 GitHub 的 `gh`。完整验收另需 JDK 和 Android SDK Build Tools，可通过 `ANDROID_HOME`、`ANDROID_SDK_ROOT` 或 `PATH` 找到 `apksigner` 和 `aapt`。

## 1. 准备发布分支

从最新的 `main` 建独立分支，在 `CHANGELOG.md` 顶部写好本版面向用户的更新说明。检查功能、FAQ、截图和下载文案是否需要同步，再运行以下命令。

```powershell
python scripts/prepare_release.py v1.2.3
git diff --check
```

脚本先检查标签、版本顺序、Android 版本码和更新说明，再统一各端版本、官网静态文件名和两处回退时间。两组发布脚本测试通过后，它会通过 `npm ci` 重装官网依赖，生成 Worker 类型，运行官网测试与构建。重复指定同一版本会保留原时间。测试失败后可检查本地差异、修正并重试，不会自动提交或上传。

用浏览器检查官网首屏、版本号和下载区。只需核对版本时可单独运行 `python scripts/bump_version.py --check --tag v1.2.3`。

## 2. 合并、打标签并确认三端推广

发布授权应明确覆盖本次版本、推送分支、提 PR、检查通过后合并、打标签和部署官网。复核差异，通过受保护分支的正常 PR 流程合入。核对合并提交及其主分支检查，确保目标标签尚不存在，再将正式标签推送到该提交。不要为测试流程复用已发布标签。

GitHub 接受标签并创建工作流后，可同时等待 Android、Windows 和 Docker 三条发布工作流。

```powershell
python scripts/verify_release.py v1.2.3 --builds-only
```

脚本核对标签指向、仓库、提交、触发事件及每个构建和推广作业。未出现的工作流、失败或跳过的推广都会阻止通过。若标签刚推送还没有运行记录，先查 Actions 再重试只读核验。无需重推标签。主分支的 `edge` 镜像不能代替稳定版。

## 3. 同步官网并验收

三端推广通过后，从相同发布提交的干净工作区按[官网说明](../website/README.md)部署。先确认依赖已按锁文件安装。在 Windows 上可用 `npm.cmd --prefix website run deploy`。复核线上浏览器中的首页、下载入口和本版变化后执行完整验收。

```powershell
python scripts/verify_release.py v1.2.3 --report "$env:TEMP/flame-v1.2.3.json"
```

验收只读最新正式版，成功后写入一个新报告，不能覆盖已有文件。它会再次核对推广结果，并检查以下内容。

- GitHub Release 七个必要附件、官网首屏、`/api/release` 的 R2 来源及三端 `latest.json`。
- 经官网下载入口跳转到预期下载地址，每个文件正常只传一遍。比对字节数、GitHub 摘要、SHA-256 清单、Android 包名及签名证书、Windows 安装包更新签名和便携包结构。
- GHCR 的 `v1.2.3`、`1.2.3`、`latest` 三个索引摘要、源码提交及两个架构的子清单。镜像不在本地安装或启动。

此检查不会安装软件、执行下载的程序或发消息。它不能代替设备升级测试或线上发送验证。签名证书或更新公钥轮换前需用独立可信来源确认，并同步脚本中的公开校验值。

## 提速机制与回退

- 后端通过四个隔离的 pytest 进程执行。Android 和镜像发布只复用同仓库、同提交的 `main` 推送检查，逐项确认作业和步骤。来源不符或证据不足会重新执行完整检查，明确失败时停止发布。手动运行仍执行完整检查。
- Windows 在主分支依赖或工作流变更时预编译锁定的 Rust 依赖，移除空入口产物。标签构建只读缓存，未命中时正常编译。正式包的业务代码、签名与冒烟测试仍在发布时执行。
- 只修改官网或文档时不构建主分支镜像。[GitHub 的路径过滤规则](https://docs.github.com/en/actions/reference/workflows-and-actions/workflow-syntax#onpushpull_requestpull_request_targetpathspaths-ignore)不会过滤标签推送。三端保留原有不可变产物检查、稳定版本顺序和[推广保护](android-update-r2.md)。
