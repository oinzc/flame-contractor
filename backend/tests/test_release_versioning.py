"""全端统一版本号同步脚本与 GitHub Release 发版流水线一致性契约测试。"""

from __future__ import annotations

import importlib.util
import json
from pathlib import Path
import subprocess
import sys

import pytest
import yaml

from app.core.config import Settings

REPO_ROOT = Path(__file__).resolve().parents[2]


def _load_bump_version_module():
    script_path = REPO_ROOT / "scripts" / "bump_version.py"
    assert script_path.is_file(), f"缺少版本同步脚本：{script_path}"
    spec = importlib.util.spec_from_file_location("bump_version", script_path)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def _write_bytes(path: Path, text: str, newline: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    normalized = text.replace("\r\n", "\n").replace("\n", newline)
    path.write_bytes(normalized.encode("utf-8"))


def _create_fixture_repo(root: Path, version: str = "0.3.0") -> dict[str, bytes]:
    """在临时目录构造包含所有版本声明文件的最小夹具仓库。"""
    files: dict[str, tuple[str, str]] = {
        "backend/app/core/config.py": (
            'class Settings:\n    app_name: str = "Flame Contractor"\n    version: str = "'
            + version
            + '"\n',
            "\n",
        ),
        "backend/pyproject.toml": (
            '[project]\nname = "flame-contractor-backend"\nversion = "'
            + version
            + '"\n\n[tool.pytest.ini_options]\naddopts = "-q"\n',
            "\r\n",
        ),
        "frontend/package.json": (
            json.dumps(
                {
                    "name": "flame-contractor-console",
                    "version": version,
                    "dependencies": {"react": "^19.2.8"},
                },
                indent=2,
            )
            + "\n",
            "\n",
        ),
        "frontend/package-lock.json": (
            json.dumps(
                {
                    "name": "flame-contractor-console",
                    "version": version,
                    "lockfileVersion": 3,
                    "packages": {
                        "": {"name": "flame-contractor-console", "version": version},
                        "node_modules/some-dep": {"version": version},
                    },
                },
                indent=2,
            )
            + "\n",
            "\r\n",
        ),
        "desktop/package.json": (
            json.dumps({"name": "flame-contractor-desktop", "version": version}, indent=2) + "\n",
            "\n",
        ),
        "desktop/package-lock.json": (
            json.dumps(
                {
                    "name": "flame-contractor-desktop",
                    "version": version,
                    "lockfileVersion": 3,
                    "packages": {
                        "": {"name": "flame-contractor-desktop", "version": version},
                        "node_modules/some-dep": {"version": version},
                    },
                },
                indent=2,
            )
            + "\n",
            "\n",
        ),
        "desktop/src-tauri/tauri.conf.json": (
            json.dumps(
                {
                    "productName": "Flame Contractor",
                    "version": version,
                    "bundle": {"resources": {"resources/backend": "backend"}},
                },
                indent=2,
            )
            + "\n",
            "\r\n",
        ),
        "desktop/src-tauri/Cargo.toml": (
            '[package]\nname = "flame-contractor-desktop"\nversion = "'
            + version
            + '"\nedition = "2021"\n\n[dependencies]\nserde = { version = "1" }\n',
            "\r\n",
        ),
        "desktop/src-tauri/Cargo.lock": (
            '[[package]]\nname = "web_atoms"\nversion = "'
            + version
            + '"\n\n[[package]]\nname = "flame-contractor-desktop"\nversion = "'
            + version
            + '"\ndependencies = [\n "serde",\n]\n',
            "\r\n",
        ),
        "android/app/build.gradle.kts": (
            'val requestedVersionName = (project.findProperty("versionName") as String?)?.takeIf { it.isNotBlank() } ?: "'
            + version
            + '-dev"\n',
            "\n",
        ),
    }
    repo_url = "https://github.com/oinzc/flame-contractor/releases"
    release_url = f"{repo_url}/tag/v{version}"
    assets = {
        "android": f"FlameContractor-{version}-android-universal-release.apk",
        "windows": f"Flame.Contractor_{version}_x64-setup.exe",
        "windows-portable": f"FlameContractor-{version}-windows-x64-portable.zip",
        "sha256-android": "SHA256SUMS-android.txt",
        "sha256-windows": "SHA256SUMS-windows.txt",
    }
    asset_lines = [
        f"    '{key}': {{ name: '{name}', version: '{version}', tag: 'v{version}', "
        f"releaseUrl: '{release_url}', githubUrl: '{repo_url}/download/v{version}/{name}' }},"
        for key, name in assets.items()
    ]
    html_asset_lines = [
        f'<span data-asset-name="{key}">{assets[key]}</span>'
        for key in ("android", "windows", "windows-portable")
    ]
    files.update({
        "website/package.json": (files["frontend/package.json"][0], "\n"),
        "website/package-lock.json": (files["frontend/package-lock.json"][0], "\r\n"),
        "website/worker/release.ts": (
            f"export const BASELINE_TAG = 'v{version}'\n"
            "export const BASELINE_PUBLISHED_AT = '2025-01-01T00:00:00Z'\n", "\n",
        ),
        "website/src/release.ts": (
            "export const DEFAULT_RELEASE: ReleaseData = {\n"
            "  publishedAt: '2025-01-01T00:00:00Z',\n"
            f"  tag: 'v{version}',\n  version: '{version}',\n  releaseUrl: '{release_url}',\n"
            "  assets: {\n" + "\n".join(asset_lines) + "\n  },\n}\n"
            f"const historical = 'v{version}'\n",
            "\r\n",
        ),
        "website/index.html": (
            f'<span id="nav-version">v{version}</span>\n'
            f'<span id="hero-version-tag">v{version}</span>\n'
            f'<code id="dl-version-text">v{version}</code>\n'
            f'<span id="dl-android-btn-label">国内直连下载 APK（v{version}）</span>\n'
            + "\n".join(html_asset_lines) + "\n"
            f'<img alt="实拍 v{version}" data-zoom-caption="实拍 v{version}">\n'
            f'<span data-asset-name="sha256-windows">历史 v{version}</span>\n',
            "\n",
        ),
        "website/tests/worker.test.ts": (
            f"test('GET /api/release falls back cleanly to baseline v{version} when upstream is unreachable', async () => {{\n"
            f"  assert.equal(data.tag, BASELINE_TAG)\n  assert.equal(data.tag, 'v{version}')\n}})\n"
            f"test('other version', () => {{\n  assert.equal(data.tag, 'v{version}')\n}})\n",
            "\n",
        ),
    })
    raw_before: dict[str, bytes] = {}
    for rel, (content, nl) in files.items():
        path = root / rel
        _write_bytes(path, content, nl)
        raw_before[rel] = path.read_bytes()
    return raw_before


def test_validate_semver_accepts_valid_and_rejects_invalid():
    mod = _load_bump_version_module()

    for valid in ("0.4.0", "1.2.3", "0.5.0-rc.1", "1.0.0-beta.2"):
        assert mod.validate_semver(valid) == valid

    for invalid in ("v0.5.0", "0.5", "01.2.3", "0.5.0+build.1", "", "  ", "0.5.0;echo"):
        with pytest.raises(ValueError):
            mod.validate_semver(invalid)


def test_bump_and_check_updates_only_target_packages_and_preserves_third_party_and_line_endings(
    tmp_path: Path,
):
    mod = _load_bump_version_module()
    _create_fixture_repo(tmp_path, version="0.3.0")

    updated = mod.bump_repo_versions(tmp_path, "0.5.0")
    assert len(updated) == 16

    assert mod.check_repo_versions(tmp_path) == "0.5.0"
    assert mod.check_repo_versions(tmp_path, tag="v0.5.0") == "0.5.0"

    # 第三方依赖与非本仓 crate 版本号严禁被误改
    cargo_lock = (tmp_path / "desktop/src-tauri/Cargo.lock").read_bytes()
    assert b'name = "web_atoms"\r\nversion = "0.3.0"' in cargo_lock
    assert b'name = "flame-contractor-desktop"\r\nversion = "0.5.0"' in cargo_lock

    for lock_rel in ("frontend/package-lock.json", "desktop/package-lock.json", "website/package-lock.json"):
        lock_data = json.loads((tmp_path / lock_rel).read_text(encoding="utf-8"))
        assert lock_data["version"] == "0.5.0"
        assert lock_data["packages"][""]["version"] == "0.5.0"
        assert lock_data["packages"]["node_modules/some-dep"]["version"] == "0.3.0"

    gradle_text = (tmp_path / "android/app/build.gradle.kts").read_text(encoding="utf-8")
    assert '"0.5.0-dev"' in gradle_text

    # 保留原文件 CRLF 与 LF 换行符
    assert b"\r\n" in (tmp_path / "backend/pyproject.toml").read_bytes()
    assert b"\r\n" in (tmp_path / "desktop/src-tauri/tauri.conf.json").read_bytes()
    assert b"\r\n" in cargo_lock
    assert b"\r\n" not in (tmp_path / "backend/app/core/config.py").read_bytes()
    assert b"\r\n" not in (tmp_path / "frontend/package.json").read_bytes()
    assert b"\r\n" not in (tmp_path / "android/app/build.gradle.kts").read_bytes()

    website = tmp_path / "website"
    assert json.loads((website / "package.json").read_bytes())["version"] == "0.5.0"
    assert "BASELINE_TAG = 'v0.5.0'" in (website / "worker/release.ts").read_text()
    fallback = (website / "src/release.ts").read_bytes().decode("utf-8")
    assert fallback.count("version: '0.5.0'") == 6
    assert fallback.count("tag: 'v0.5.0'") == 6
    assert fallback.count("/releases/tag/v0.5.0") == 6
    assert fallback.count("/releases/download/v0.5.0/") == 5
    assert "'Flame.Contractor_0.5.0_x64-setup.exe'" in fallback
    assert "const historical = 'v0.3.0'\r\n" in fallback
    html = (website / "index.html").read_text(encoding="utf-8")
    assert html.count("0.5.0") == 7
    assert 'alt="实拍 v0.3.0" data-zoom-caption="实拍 v0.3.0"' in html
    assert 'data-asset-name="sha256-windows">历史 v0.3.0' in html
    worker_tests = (website / "tests/worker.test.ts").read_text()
    assert "baseline v0.5.0 when upstream is unreachable" in worker_tests
    assert worker_tests.count("assert.equal(data.tag, 'v0.5.0')") == 1
    assert worker_tests.count("assert.equal(data.tag, 'v0.3.0')") == 1


@pytest.mark.parametrize(("path", "before", "after"), [
    ("package.json", '"version": "0.3.0"', '"version": "0.3.1"'),
    ("package-lock.json", '"version": "0.3.0"', '"version": "0.3.1"'),
    ("worker/release.ts", "'v0.3.0'", "'v0.3.1'"),
    ("src/release.ts", "download/v0.3.0/Flame.Contractor_0.3.0", "download/v0.3.0/Flame.Contractor_0.3.1"),
    ("src/release.ts", "version: '0.3.0', tag:", "version: '0.3.1', tag:"),
    ("index.html", 'data-asset-name="windows">Flame.Contractor_0.3.0', 'data-asset-name="windows">Flame.Contractor_0.3.1'),
    ("tests/worker.test.ts", "data.tag, 'v0.3.0'", "data.tag, 'v0.3.1'"),
])
def test_website_version_drift_is_detected(tmp_path: Path, path: str, before: str, after: str):
    mod = _load_bump_version_module()
    _create_fixture_repo(tmp_path)
    target = tmp_path / "website" / path
    raw = target.read_bytes()
    assert before.encode() in raw
    target.write_bytes(raw.replace(before.encode(), after.encode(), 1))
    with pytest.raises(ValueError, match=f"website/{path}"):
        mod.check_repo_versions(tmp_path)


def test_check_detects_lockfile_android_and_tag_drift(tmp_path: Path):
    mod = _load_bump_version_module()

    # 1) frontend/package-lock.json 的 packages[""] 漂移
    _create_fixture_repo(tmp_path / "c1", version="0.5.0")
    lock_path = tmp_path / "c1/frontend/package-lock.json"
    lock_obj = json.loads(lock_path.read_text(encoding="utf-8"))
    lock_obj["packages"][""]["version"] = "0.4.0"
    lock_path.write_text(json.dumps(lock_obj, indent=2) + "\n", encoding="utf-8")
    with pytest.raises(ValueError, match="package-lock.json"):
        mod.check_repo_versions(tmp_path / "c1")

    # 2) android/app/build.gradle.kts 缺少 -dev 后缀或版本不一致
    _create_fixture_repo(tmp_path / "c2", version="0.5.0")
    gradle_path = tmp_path / "c2/android/app/build.gradle.kts"
    gradle_path.write_text(
        'val requestedVersionName = (project.findProperty("versionName") as String?)?.takeIf { it.isNotBlank() } ?: "0.5.0"\n',
        encoding="utf-8",
    )
    with pytest.raises(ValueError, match="build.gradle.kts|-dev"):
        mod.check_repo_versions(tmp_path / "c2")

    _create_fixture_repo(tmp_path / "c2b", version="0.5.0")
    (tmp_path / "c2b/android/app/build.gradle.kts").write_text(
        'val requestedVersionName = (project.findProperty("versionName") as String?)?.takeIf { it.isNotBlank() } ?: "0.4.0-dev"\n',
        encoding="utf-8",
    )
    with pytest.raises(ValueError, match="build.gradle.kts|不一致"):
        mod.check_repo_versions(tmp_path / "c2b")

    # 3) desktop/src-tauri/Cargo.lock 未更新
    _create_fixture_repo(tmp_path / "c3", version="0.5.0")
    cargo_lock_path = tmp_path / "c3/desktop/src-tauri/Cargo.lock"
    cargo_lock_path.write_text(
        cargo_lock_path.read_text(encoding="utf-8").replace(
            'name = "flame-contractor-desktop"\nversion = "0.5.0"',
            'name = "flame-contractor-desktop"\nversion = "0.4.0"',
        ),
        encoding="utf-8",
    )
    with pytest.raises(ValueError, match="Cargo.lock"):
        mod.check_repo_versions(tmp_path / "c3")

    # 4) Git tag 不匹配或缺少前导 v
    _create_fixture_repo(tmp_path / "c4", version="0.5.0")
    with pytest.raises(ValueError, match="tag|v0.4.0"):
        mod.check_repo_versions(tmp_path / "c4", tag="v0.4.0")
    with pytest.raises(ValueError, match="tag|v"):
        mod.check_repo_versions(tmp_path / "c4", tag="0.5.0")


def test_bump_is_atomic_when_target_file_is_missing_or_malformed(tmp_path: Path):
    mod = _load_bump_version_module()

    # 1) 缺失 Android 文件时其余 9 个文件不得被改写
    r1 = tmp_path / "missing_android"
    raw1 = _create_fixture_repo(r1, version="0.3.0")
    (r1 / "android/app/build.gradle.kts").unlink()
    with pytest.raises((FileNotFoundError, ValueError)):
        mod.bump_repo_versions(r1, "0.6.0")
    for rel, expected_bytes in raw1.items():
        if rel != "android/app/build.gradle.kts":
            assert (r1 / rel).read_bytes() == expected_bytes

    # 2) Cargo.toml 格式异常时其余 9 个文件不得被改写
    r2 = tmp_path / "malformed_cargo"
    raw2 = _create_fixture_repo(r2, version="0.3.0")
    (r2 / "desktop/src-tauri/Cargo.toml").write_text(
        '[package]\nname = "flame-contractor-desktop"\n',
        encoding="utf-8",
    )
    broken_cargo_bytes = (r2 / "desktop/src-tauri/Cargo.toml").read_bytes()
    with pytest.raises(ValueError):
        mod.bump_repo_versions(r2, "0.6.0")
    for rel, expected_bytes in raw2.items():
        if rel == "desktop/src-tauri/Cargo.toml":
            assert (r2 / rel).read_bytes() == broken_cargo_bytes
        else:
            assert (r2 / rel).read_bytes() == expected_bytes


def test_website_dates_are_synchronized_and_same_version_is_idempotent(tmp_path: Path):
    mod = _load_bump_version_module()
    _create_fixture_repo(tmp_path)
    worker = tmp_path / "website/worker/release.ts"
    client = tmp_path / "website/src/release.ts"
    assert mod.bump_repo_versions(tmp_path, "0.3.0") == []
    mod.bump_repo_versions(tmp_path, "0.3.1")
    date = worker.read_text().split("BASELINE_PUBLISHED_AT = '")[1].split("'")[0]
    assert date != "2025-01-01T00:00:00Z"
    assert f"publishedAt: '{date}'" in client.read_text()
    assert mod.bump_repo_versions(tmp_path, "0.3.1") == []
    client.write_text(client.read_text().replace(date, "2025-01-02T00:00:00Z"))
    with pytest.raises(ValueError, match="发布时间"):
        mod.check_repo_versions(tmp_path)
    assert mod.bump_repo_versions(tmp_path, "0.3.1") == [client]
    before = worker.read_bytes()
    client.write_text(client.read_text().replace("publishedAt:", "removed:"))
    with pytest.raises(ValueError, match="发布时间"):
        mod.bump_repo_versions(tmp_path, "0.3.2")
    assert worker.read_bytes() == before


def test_cli_check_and_set_subprocesses(tmp_path: Path):
    _create_fixture_repo(tmp_path, version="0.3.0")
    script = str(REPO_ROOT / "scripts" / "bump_version.py")

    p_set = subprocess.run(
        [sys.executable, script, "--root", str(tmp_path), "--set", "0.5.1"],
        capture_output=True,
        text=True,
    )
    assert p_set.returncode == 0, p_set.stderr

    p_ok = subprocess.run(
        [sys.executable, script, "--root", str(tmp_path), "--check", "--tag", "v0.5.1"],
        capture_output=True,
        text=True,
    )
    assert p_ok.returncode == 0, p_ok.stderr
    assert "0.5.1" in p_ok.stdout

    p_mismatch = subprocess.run(
        [sys.executable, script, "--root", str(tmp_path), "--check", "--tag", "v0.5.0"],
        capture_output=True,
        text=True,
    )
    assert p_mismatch.returncode != 0


def test_real_repo_versions_and_release_workflows_are_consistent():
    mod = _load_bump_version_module()
    assert mod.check_repo_versions(REPO_ROOT) == Settings().version

    changelog = (REPO_ROOT / "CHANGELOG.md").read_text(encoding="utf-8")
    assert "## [v0.4.0]" in changelog

    desktop_wf = yaml.safe_load(
        (REPO_ROOT / ".github/workflows/release-desktop.yml").read_text(encoding="utf-8")
    )
    desktop_steps = desktop_wf["jobs"]["build-windows"]["steps"]
    desktop_check_idx = next(
        i
        for i, s in enumerate(desktop_steps)
        if "bump_version.py" in str(s.get("run", ""))
        and "--check" in str(s.get("run", ""))
        and "--tag" in str(s.get("run", ""))
    )
    desktop_build_idx = next(
        i
        for i, s in enumerate(desktop_steps)
        if s.get("working-directory") == "desktop" and "npm run build" in str(s.get("run", ""))
    )
    assert desktop_check_idx < desktop_build_idx
    desktop_upload_run = str(desktop_steps[-1].get("run", ""))
    assert "gh release view" in desktop_upload_run
    assert "gh release create" in desktop_upload_run
    assert "gh release upload" in desktop_upload_run

    android_wf = yaml.safe_load(
        (REPO_ROOT / ".github/workflows/release-android.yml").read_text(encoding="utf-8")
    )
    android_steps = android_wf["jobs"]["build-android"]["steps"]
    android_check_idx = next(
        i
        for i, s in enumerate(android_steps)
        if "bump_version.py" in str(s.get("run", ""))
        and "--check" in str(s.get("run", ""))
        and "--tag" in str(s.get("run", ""))
    )
    android_build_idx = next(
        i
        for i, s in enumerate(android_steps)
        if ":app:assembleRelease" in str(s.get("run", ""))
    )
    assert android_check_idx < android_build_idx
    android_upload_idx, android_upload_step = next(
        (i, s)
        for i, s in enumerate(android_steps)
        if "gh release upload" in str(s.get("run", ""))
    )
    assert android_build_idx < android_upload_idx
    android_upload_run = str(android_upload_step.get("run", ""))
    assert "gh release view" in android_upload_run
    assert "gh release create" in android_upload_run
    assert "gh release upload" in android_upload_run
    assert "android_release_manifest.py" in android_upload_run


@pytest.mark.parametrize(("platform", "filename"), [
    ("android", "release-android"),
    ("windows", "release-desktop"),
    ("docker", "publish-ghcr"),
])
def test_stable_workflow_promotion_contract(platform, filename):
    jobs = _workflow_jobs(filename)
    job_name = f"promote-{platform}-stable"
    promote = jobs[job_name]
    assert promote["concurrency"] == {
        "group": job_name,
        "cancel-in-progress": False,
        "queue": "max",
    }
    assert "true" in promote["if"]
    assert "stable" in promote["if"] or "promote_latest" in promote["if"]
    assert "--check-stable-tag" in _runs(*(job for name, job in jobs.items() if name != job_name))

    readiness_steps = [
        step for job in jobs.values() for step in job["steps"] if "R2_READY" in step.get("env", {})
    ]
    readiness = next(step for step in readiness_steps if "secrets.CF_R2_ACCOUNT_ID" in step["env"]["R2_READY"])
    for setting in ("secrets.CF_R2_ACCOUNT_ID", "secrets.CF_R2_ACCESS_KEY_ID",
                    "secrets.CF_R2_SECRET_ACCESS_KEY", "secrets.CF_R2_BUCKET", "vars.FLAME_UPDATE_BASE_URL"):
        assert f"{setting} != ''" in readiness["env"]["R2_READY"]
    assert readiness["env"]["R2_READY"].count("&&") == 4
    assert f"/{platform}/latest.json" in readiness["run"]
    assert '${R2_READY}' in readiness["run"] or "$env:R2_READY" in readiness["run"]

    run = _runs(promote)
    current = f"{platform}/latest.json"
    assert f"--fetch-r2-manifest {current}" in run
    assert f"--publish-r2-manifest {current}" in run
    assert run.index("--fetch-r2-manifest") < run.index("--check-promotion") < run.index("--publish-r2-manifest")
    assert "skip_older" in run
    assert "--existing-manifest" in run
    if platform in ("android", "windows"):
        assert "--check-immutable-sha" in run
        assert run.index("--check-immutable-sha") < run.index("--check-promotion")
        assert f"SHA256SUMS-{platform}-" in run
        assert f"{platform}/releases/" in run
        if platform == "windows":
            assert "gh release upload" in run
            assert run.index("--check-immutable-sha") < run.index("gh release upload") < run.index("--publish-r2-manifest")
        if platform == "android":
            assert "--sha256sums-object-key" in run
        build = jobs["build-android" if platform == "android" else "build-windows"]
        build_url = "FLAME_UPDATE_MANIFEST_URL" if platform == "android" else "FLAME_WINDOWS_UPDATE_MANIFEST_URL"
        assert any("update_manifest_url" in str(step.get("env", {}).get(build_url)) for step in build["steps"])
        assert "update_base_url" in _runs(build)
    else:
        publish = jobs["publish-manifest"]
        assert set(publish["needs"]) == {"build-amd64", "build-arm64"}
        assert publish["outputs"]["digest"] == "${{ steps.index.outputs.digest }}"
        index = _runs(publish)
        assert "imagetools inspect --raw" in index
        assert 'application/vnd.oci.image.index.v1+json' in index
        assert '.platform.architecture == "amd64"' in index and '.platform.architecture == "arm64"' in index
        assert '.digest == $amd64' in index and '.digest == $arm64' in index
        assert '":latest"' not in index and "${IMAGE}:latest" not in index
        assert run.index("--check-promotion") < run.index("${IMAGE}:latest") < run.index("--publish-r2-manifest")
        assert '"${IMAGE}@${DIGEST}"' in run
        assert "git ls-remote --tags" in run
        for name in ("build-amd64", "build-arm64"):
            arch = _runs(jobs[name])
            assert arch.count("--build-arg FLAME_DEPLOY_FLAVOR=") == 2
            assert arch.count("--build-arg FLAME_UPDATE_MANIFEST_URL=") == 2
        assert "ARG FLAME_DEPLOY_FLAVOR=docker-custom" in (REPO_ROOT / "Dockerfile").read_text()
        assert 'ARG FLAME_UPDATE_MANIFEST_URL=""' in (REPO_ROOT / "Dockerfile").read_text()


def _workflow_jobs(filename):
    return yaml.safe_load(
        (REPO_ROOT / f".github/workflows/{filename}.yml").read_text(encoding="utf-8")
    )["jobs"]


def _runs(*jobs):
    return "\n".join(step.get("run", "") for job in jobs for step in job["steps"])


@pytest.mark.parametrize(("filename", "job_name", "source", "checks"), [
    ("release-android", "build-android", "ci-android.yml", [":app:testDebugUnitTest", ":app:lintDebug"]),
    ("publish-ghcr", "verify", "ci.yml", ["pytest -q -n 4", "npm test", "npm run build"]),
])
def test_release_reuse_keeps_full_fallback_and_signing(filename, job_name, source, checks):
    job = _workflow_jobs(filename)[job_name]
    assert job["permissions"]["actions"] == "read"
    steps = job["steps"]
    gate = next(step for step in steps if step.get("id") == "prior")
    assert gate["if"] == "github.event_name == 'push'"
    assert gate["run"] == f"python3 scripts/release_ci.py {source}"
    assert gate["env"] == {"GH_TOKEN": "${{ github.token }}"}
    for command in checks:
        step = next(step for step in steps if command in step.get("run", ""))
        assert steps.index(step) > steps.index(gate)
        assert step["if"] == "steps.prior.outputs.verified != 'true'"
    if filename == "release-android":
        build = next(step for step in steps if step.get("id") == "build_apk")
        assert "if" not in build and ":app:assembleRelease" in build["run"]
        publish = next(step for step in steps if "gh release upload" in step.get("run", ""))
        assert "steps.build_apk.outputs.signed == 'true'" in publish["if"]
        assert publish["run"].index("SHA256SUMS-android.txt") < publish["run"].rindex("gh release upload")


def test_windows_preheat_only_builds_dependencies_and_never_publishes_from_main():
    workflow = yaml.safe_load((REPO_ROOT / ".github/workflows/release-desktop.yml").read_text("utf-8"))
    events = workflow.get("on", workflow.get(True))  # PyYAML 将未加引号的 on 解析为布尔值
    assert events["push"]["tags"] == ["v*"] and events["push"]["branches"] == ["main"]
    assert "desktop/src-tauri/Cargo.lock" in events["push"]["paths"]
    assert workflow["permissions"] == {"contents": "read"}
    warm, build = (workflow["jobs"][k] for k in ("warm-rust", "build-windows"))
    assert warm["if"] == "github.event_name == 'push' && github.ref == 'refs/heads/main'"
    assert "permissions" not in warm and "secrets." not in str(warm)
    assert "gh release" not in _runs(warm)
    assert "--release --locked --features tauri/custom-protocol" in _runs(warm)
    assert "cargo clean" in _runs(warm)
    assert build["if"] == "github.event_name == 'workflow_dispatch' || startsWith(github.ref, 'refs/tags/v')"
    warm_cache, release_cache = (
        next(s["with"] for s in job["steps"] if s.get("uses", "").startswith("swatinem/rust-cache@"))
        for job in (warm, build)
    )
    assert warm_cache["shared-key"] == release_cache["shared-key"]
    assert warm_cache["workspaces"] == release_cache["workspaces"]
    assert release_cache["save-if"] == "false"
    publish = _runs(workflow["jobs"]["promote-windows-stable"])
    assert "--extract-changelog CHANGELOG.md" in publish
    assert publish.index("--notes-file") < publish.index("gh release create")
    assert publish.index("gh release upload") < publish.rindex("gh release upload") < publish.index("--check-promotion")
