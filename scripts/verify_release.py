"""并行核对官方正式版。只读 GitHub、更新清单、下载入口和公开镜像。"""

from __future__ import annotations

import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
from zipfile import BadZipFile, ZipFile

import android_release_manifest as android
from release_ci import gh_get, passed
import release_manifest as manifest

REPO = "oinzc/flame-contractor"
SITE = "https://flame.20190415.cloud"
DL = "https://dl.20190415.cloud"
GH = f"https://github.com/{REPO}/releases"
UA = "FlameContractor-Monitor/1.0"
PLATFORMS = ("android", "windows", "docker")
RELEASE_JOBS = {
    "release-android.yml": {"构建独立 Android APK (Universal)", "推广 Android 稳定更新"},
    "release-desktop.yml": {"构建 Windows NSIS 安装包 (x64)", "推广 Windows 稳定更新"},
    "publish-ghcr.yml": {
        "发布前单测与构建门禁", "构建与冒烟 (linux/amd64)", "构建与冒烟 (linux/arm64)",
        "合并发布多架构 Manifest", "推广 Docker 稳定镜像",
    },
}
# 从已验证的 v0.12.7 官方应用取得，不从待验证的清单取得。换签时独立核实后更新。
WINDOWS_PUBLIC_KEY = "ptWzDFGxRI/OGbXrCZd1srPTdwJakQBl5xGKL+a1HvY="
ANDROID_CERT = "4fe7ba5df1b76f852315e19c48a8b718f5eb504beade3eb22a8bd780fb29e7a8"


def require(ok: bool, reason: str) -> None:
    if not ok:
        raise ValueError(reason)


def names(version: str) -> dict[str, str]:
    return {
        "android": f"FlameContractor-{version}-android-universal-release.apk",
        "windows": f"Flame.Contractor_{version}_x64-setup.exe",
        "windows-portable": f"FlameContractor-{version}-windows-x64-portable.zip",
        "sha256-android": "SHA256SUMS-android.txt",
        "sha256-windows": "SHA256SUMS-windows.txt",
    }


def download_url(version: str, key: str) -> str:
    platform = "android" if key.endswith("android") else "windows"
    name = names(version)[key]
    if key.startswith("sha256-"):
        name = name.replace(".txt", f"-{version}.txt")
    return f"{DL}/{platform}/releases/{name}"


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None  # 只跟随官网跳往预期下载地址的一跳，令牌不跨主机。


def request(url, *, method="GET", target=None, headers=None, consume=None):
    """显式设置每跳 UA，普通响应限长。连接中断时从头重试一次。"""
    req = urllib.request.Request(
        url, method=method, headers={"User-Agent": UA, "Accept-Encoding": "identity", **(headers or {})}
    )
    for attempt in range(2):
        try:
            try:
                reply = urllib.request.build_opener(NoRedirect).open(req, timeout=90)
            except urllib.error.HTTPError as exc:
                exc.close()
                if target and exc.code in (301, 302, 303, 307, 308):
                    require(exc.headers.get("Location") == target, f"下载跳转异常 {url}")
                    return request(target, method=method, consume=consume)
                if exc.code < 500 and exc.code not in (408, 429):
                    raise ValueError(f"HTTP {exc.code} {url}") from None
                raise
            with reply:
                require(not target and reply.status == 200, f"HTTP 状态或跳转异常 {url}")
                if consume:
                    return consume(reply)
                body = reply.read(2_000_001)
                require(len(body) <= 2_000_000, f"响应过大 {url}")
                return body, reply.headers
        except (OSError, http.client.HTTPException):
            if attempt:
                raise


def check_workflows(tag: str, sha: str, *, wait: bool) -> dict:
    """只认这个标签的 push，不用 main、手动运行或跳过的推广替代。"""
    base = f"repos/{REPO}/actions/runs"
    runs = gh_get(f"{base}?head_sha={sha}&event=push&branch={tag}&per_page=100")["workflow_runs"]

    def check(filename):
        matches = [r for r in runs if r["path"] == f".github/workflows/{filename}"]
        require(len(matches) == 1, f"{tag} 的 {filename} 尚未出现或有多个运行，请核对后再试")
        run = matches[0]
        run_id = run["id"]
        url = f"https://github.com/{REPO}/actions/runs/{run_id}"
        if wait and run["status"] != "completed":
            print(f"等待 {filename} {url}", flush=True)
            subprocess.run(["gh", "run", "watch", str(run_id), "--repo", REPO, "--compact",
                            "--interval", "15", "--exit-status"], check=False, timeout=3600,
                           stdout=subprocess.DEVNULL)
            run = gh_get(f"{base}/{run_id}")
        require(run["head_sha"] == sha and run["head_branch"] == tag and run["event"] == "push"
                and run["path"] == f".github/workflows/{filename}" and run["id"] == run_id
                and run["repository"]["full_name"] == run["head_repository"]["full_name"] == REPO
                and passed(run), f"{filename} 未通过或运行来源不符 {url}")
        jobs = gh_get(f"{base}/{run_id}/jobs?filter=latest&per_page=100")["jobs"]
        for name in RELEASE_JOBS[filename]:
            selected = [j for j in jobs if j["name"] == name]
            require(len(selected) == 1 and passed(selected[0]) and selected[0]["run_id"] == run_id
                    and selected[0]["head_sha"] == sha and selected[0]["head_branch"] == tag,
                    f"{name} 缺失、跳过或未通过 {url}")
        print(f"{filename} 构建与推广通过 {url}", flush=True)
        return filename, {"url": url, "attempt": run["run_attempt"], "jobs": sorted(RELEASE_JOBS[filename])}

    with ThreadPoolExecutor(3) as pool:
        return dict(pool.map(check, RELEASE_JOBS))


def github_release(tag: str, folder: Path) -> tuple[dict, dict]:
    info = gh_get(f"repos/{REPO}/releases/latest")
    require(info["tag_name"] == tag and not info["draft"] and not info["prerelease"]
            and info["html_url"] == f"{GH}/tag/{tag}", "GitHub 最新正式版不匹配")
    assets = {a["name"]: a for a in info["assets"]}
    expected = set(names(tag[1:]).values()) | {"latest.json", "windows-latest.json"}
    require(expected <= assets.keys() and len(assets) == len(info["assets"]), "正式附件未齐或重名")
    for filename in expected:
        item = assets[filename]
        require(item["state"] == "uploaded" and item["size"] > 0
                and re.fullmatch("sha256:[0-9a-f]{64}", item["digest"] or "")
                and item["browser_download_url"] == f"{GH}/download/{tag}/{filename}",
                f"GitHub 附件元数据异常 {filename}")
    subprocess.run(
        ["gh", "release", "download", tag, "--repo", REPO, "--dir", str(folder),
         "--pattern", "latest.json", "--pattern", "windows-latest.json"],
        check=True, timeout=120,
    )
    manifests = {}
    for platform, name in (("android", "latest.json"), ("windows", "windows-latest.json")):
        blob = (folder / name).read_bytes()
        verify_bytes(assets[name], len(blob), hashlib.sha256(blob).hexdigest())
        manifests[platform] = json.loads(blob)
    return assets, manifests


def verify_bytes(meta: dict, size: int, digest: str) -> None:
    require(size == meta["size"] and "sha256:" + digest == meta["digest"],
            f"文件长度或 SHA-256 不符 {meta['name']}")


def check_manifest(tag: str, platform: str, doc: dict, assets: dict, *, r2: bool) -> None:
    version, filenames = tag[1:], names(tag[1:])
    require(doc["platform"] == platform and doc["versionName"] == version
            and doc["releasePageUrl"] == f"{GH}/tag/{tag}" and doc["changelog"].strip()
            and doc["recentReleases"][0]["versionName"] == version, f"{platform} 更新清单不匹配")
    if platform == "android":
        apk = assets[filenames["android"]]
        verify_bytes(apk, doc["fileSize"], doc["sha256"])
        require(doc["versionCode"] == android.compute_version_code(version)
                and 0 <= doc["minVersionCode"] <= doc["versionCode"]
                and doc["downloadUrl"] == download_url(version, "android"), "Android 版本或地址异常")
        # GitHub 原始清单允许没有此字段，推广到 R2 后必须包含版本化校验文件地址。
        if r2 or "sha256sumsUrl" in doc:
            require(doc.get("sha256sumsUrl") == download_url(version, "sha256-android"),
                    "Android 校验文件地址 sha256sumsUrl 缺失或异常")
    elif platform == "windows":
        for field, key in (("installer", "windows"), ("portable", "windows-portable"),
                           ("sha256sums", "sha256-windows")):
            record, name = doc["assets"][field], filenames[key]
            require(record["filename"] == name and record["downloadUrl"] == download_url(version, key)
                    and record["fallbackUrl"] == f"{GH}/download/{tag}/{name}", f"{field} 地址异常")
            if field != "sha256sums":
                verify_bytes(assets[name], record["fileSize"], record["sha256"])
        installer = doc["assets"]["installer"]
        message = manifest.canonical_windows_installer_signing_message(
            version, installer["filename"], installer["fileSize"], installer["sha256"]
        )
        require(manifest.ed25519_verify_bytes(WINDOWS_PUBLIC_KEY, installer["signature"], message),
                "Windows 安装包更新签名无效")


def check_site(tag: str, site: dict, html: str, assets: dict) -> None:
    version = tag[1:]
    require(site["tag"] == tag and site["version"] == version and site["source"] == "r2"
            and site["releaseUrl"] == f"{GH}/tag/{tag}", "官网版本落后或处于回退状态")
    for element in ("nav-version", "hero-version-tag", "dl-version-text"):
        require(f'id="{element}">{tag}<' in html, f"官网静态版本未同步 {element}")
    for key, name in names(version).items():
        record = site["assets"][key]
        require(record["name"] == name and record["tag"] == tag and record["version"] == version
                and record["r2Url"] == record["directDownloadUrl"] == download_url(version, key)
                and record["githubUrl"] == f"{GH}/download/{tag}/{name}"
                and record["releaseUrl"] == f"{GH}/tag/{tag}"
                and record["proxyUrl"] == f"/download/{key}", f"官网地址不符 {key}")
        if not key.startswith("sha256-"):
            require(name in html, f"官网静态文件名未同步 {name}")
            verify_bytes(assets[name], record["size"], record["sha256"])


def check_sums(version: str, key: str, text: str, assets: dict) -> None:
    files = names(version)
    targets = ("android",) if key == "sha256-android" else ("windows", "windows-portable")
    expected = {files[k]: assets[files[k]]["digest"] for k in targets}
    rows = text.strip().splitlines()
    found = {}
    for row in rows:
        pair = re.fullmatch(r"([a-fA-F0-9]{64})\s+\*?(.+)", row.strip())
        require(pair is not None, f"{key} 格式不合法")
        found[pair[2]] = "sha256:" + pair[1].lower()
    require(len(rows) == len(expected) and found == expected, f"{key} 内容不匹配")


def android_tools() -> tuple[str, str]:
    extension = ".bat" if os.name == "nt" else ""
    for var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        if not os.environ.get(var):
            continue
        builds = Path(os.environ[var]) / "build-tools"
        versions = [d for d in builds.glob("*") if re.fullmatch(r"\d+\.\d+\.\d+", d.name)]
        for d in sorted(versions, key=lambda p: tuple(map(int, p.name.split("."))), reverse=True):
            tools = d / ("apksigner" + extension), d / ("aapt.exe" if os.name == "nt" else "aapt")
            if all(t.is_file() for t in tools):
                return tuple(map(str, tools))
    signer, aapt = shutil.which("apksigner"), shutil.which("aapt")
    require(signer and aapt, "完整验收需要 Android SDK Build Tools（apksigner、aapt）")
    return signer, aapt


def check_apk(apk: Path, version: str) -> None:
    signer, aapt = android_tools()
    cert = subprocess.check_output(
        [signer, "verify", "--verbose", "--print-certs", str(apk)], timeout=90
    ).decode(errors="replace")
    require(re.findall(r"Signer #\d+ certificate SHA-256 digest: ([\da-f]+)", cert) == [ANDROID_CERT]
            and "Verified using v2 scheme (APK Signature Scheme v2): true" in cert, "APK 签名证书不符")
    package = subprocess.check_output([aapt, "dump", "badging", str(apk)], timeout=60)
    label = (f"package: name='io.github.oinzc.flamecontractor' "
             f"versionCode='{android.compute_version_code(version)}' versionName='{version}'")
    require(package.startswith(label.encode()), "APK 包名或版本不符")


def download(version: str, key: str, assets: dict, folder: Path) -> dict:
    filename = names(version)[key]
    item = assets[filename]
    url, target = f"{SITE}/download/{key}", download_url(version, key)
    _, headers = request(url, method="HEAD", target=target)
    if "Content-Length" in headers:
        require(int(headers["Content-Length"]) == item["size"], f"HEAD 文件长度错误 {key}")
    dest = folder / filename

    def save(stream):
        digest, count = hashlib.sha256(), 0
        with dest.open("wb") as f:
            while chunk := stream.read(512 * 1024):
                count += len(chunk)
                require(count <= item["size"], f"下载内容超出声明长度 {key}")
                digest.update(chunk)
                f.write(chunk)
        return count, digest.hexdigest()

    size, digest = request(url, target=target, consume=save)
    verify_bytes(item, size, digest)
    if key.startswith("sha256-"):
        check_sums(version, key, dest.read_text(encoding="utf-8-sig"), assets)
    elif key == "android":
        check_apk(dest, version)
    elif key == "windows-portable":
        with ZipFile(dest) as archive:
            prefix = f"FlameContractor-{version}-portable/"
            require(all(prefix + f in archive.namelist() for f in
                        ("Flame Contractor.exe", "backend/flame-backend.exe", ".flame-portable"))
                    and archive.testzip() is None, "Windows 便携包不完整")
    print(f"{key}  {size:,} B  sha256:{digest}", flush=True)
    return {"name": filename, "url": url, "target": target, "bytes": size, "sha256": digest}


def check_images(version: str, sha: str, doc: dict) -> dict:
    architectures = {"linux/amd64", "linux/arm64"}
    require(doc["stableTag"] == f"v{version}" and doc["image"] == f"ghcr.io/{REPO}"
            and set(doc["architectures"]) == architectures, "Docker 稳定标签或架构错误")
    token_url = f"https://ghcr.io/token?service=ghcr.io&scope=repository:{REPO}:pull"
    token = json.loads(request(token_url)[0])["token"]
    index_type = "application/vnd.oci.image.index.v1+json"

    def get(ref, media_type, expected):
        raw, headers = request(f"https://ghcr.io/v2/{REPO}/manifests/{ref}", headers={
            "Authorization": "Bearer " + token, "Accept": media_type,
        })
        require("sha256:" + hashlib.sha256(raw).hexdigest() == headers["Docker-Content-Digest"]
                == expected, f"GHCR 摘要不符 {ref}")
        data = json.loads(raw)
        require(data["schemaVersion"] == 2 and data["mediaType"] == media_type,
                f"GHCR 清单格式不符 {ref}")
        return data

    with ThreadPoolExecutor(max_workers=3) as pool:
        tags = (f"v{version}", version, "latest")
        # 三个标签均要求匹配同一个实际摘要，子清单只需逐架构读取一遍。
        indexes = list(pool.map(lambda tag: get(tag, index_type, doc["digest"]), tags))
        index = indexes[0]
        require(index["annotations"]["org.opencontainers.image.revision"] == sha, "镜像提交不符")
        children = {}
        for item in index["manifests"]:
            platform, digest = item["platform"], item["digest"]
            key = f"{platform['os']}/{platform['architecture']}"
            require(key in architectures and key not in children
                    and re.fullmatch("sha256:[0-9a-f]{64}", digest), f"架构或摘要异常 {key}")
            children[key] = digest
        require(set(children) == architectures and len(set(children.values())) == 2, "镜像架构不齐")
        for child in pool.map(lambda d: get(d, "application/vnd.oci.image.manifest.v1+json", d),
                              children.values()):
            require(child["layers"] and child["config"]["size"] > 0, "子镜像未包含层或配置")
    return {"tags": tags, "digest": doc["digest"], "platforms": children, "revision": sha}


def verify(tag: str, *, builds_only: bool = False) -> dict:
    require(bool(re.fullmatch(r"v\d+\.\d+\.\d+", tag)) and manifest.is_stable_semver_tag(tag),
            "只支持 vX.Y.Z 形式的正式版本")
    version = tag[1:]
    android.compute_version_code(version)
    start = time.monotonic()
    sha = gh_get(f"repos/{REPO}/commits/refs/tags/{tag}", timeout=60)["sha"]
    require(bool(re.fullmatch("[0-9a-f]{40}", sha)), "GitHub 标签提交无效")
    if builds_only:
        workflows = check_workflows(tag, sha, wait=True)
        return {"tag": tag, "commit": sha, "workflows": workflows,
                "seconds": round(time.monotonic() - start, 2)}
    android_tools()
    with tempfile.TemporaryDirectory(prefix="flame-verify-") as tmp, ThreadPoolExecutor(6) as pool:
        folder = Path(tmp)
        release = pool.submit(github_release, tag, folder)
        workflows = pool.submit(check_workflows, tag, sha, wait=False)
        site = pool.submit(request, f"{SITE}/api/release")
        page = pool.submit(request, f"{SITE}/")
        remote = {p: pool.submit(request, f"{DL}/{p}/latest.json") for p in PLATFORMS}
        assets, github = release.result()
        checked = workflows.result()
        check_site(tag, json.loads(site.result()[0]), page.result()[0].decode("utf-8"), assets)
        for platform, response in remote.items():
            data = json.loads(response.result()[0])
            check_manifest(tag, platform, data, assets, r2=True)
            if platform == "docker":
                images = pool.submit(check_images, version, sha, data)
            else:
                check_manifest(tag, platform, github[platform], assets, r2=False)
                require(github[platform]["changelog"] == data["changelog"],
                        f"{platform} GitHub 与 R2 更新说明不同")
        transfers = {k: pool.submit(download, version, k, assets, folder) for k in names(version)}
        files = {k: future.result() for k, future in transfers.items()}
        return {"tag": tag, "commit": sha, "release": f"{GH}/tag/{tag}", "assets": files,
                "androidCertificate": ANDROID_CERT, "windowsUpdateSignature": "verified",
                "workflows": checked, "image": images.result(), "seconds": round(time.monotonic() - start, 2)}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("tag", help="已发布的正式标签，如 v0.12.8")
    parser.add_argument("--builds-only", action="store_true", help="并行等待并核对三端构建和推广，跳过官网与下载验收")
    parser.add_argument("--report", type=Path, help="保存 JSON 验收记录，不覆盖已有文件")
    args = parser.parse_args()
    try:
        if args.report and args.report.exists():
            raise ValueError("验收记录已存在，请换新路径")
        result = verify(args.tag, builds_only=args.builds_only)
        if args.report:
            with args.report.open("x", encoding="utf-8") as out:
                json.dump(result, out, indent=2, ensure_ascii=False)
        if args.builds_only:
            print(f"{args.tag} 三端构建和推广通过。尚未核对线上官网和产物。")
        else:
            print(f"{args.tag} 三端构建、推广、官网、下载、签名与镜像通过，用时 {result['seconds']} 秒。未执行安装。")
        return 0
    except KeyError as exc:
        print(f"验收未通过，缺少必填字段 {exc}", file=sys.stderr)
        return 1
    except (OSError, ValueError, TypeError, AttributeError, IndexError, BadZipFile,
            subprocess.SubprocessError, http.client.HTTPException) as exc:
        print(f"验收未通过，{exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
