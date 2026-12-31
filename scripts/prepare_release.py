"""在本地准备三端正式版，更新版本声明，验证发布工具并构建官网。"""

from __future__ import annotations

import argparse
from concurrent.futures import ThreadPoolExecutor
import os
from pathlib import Path
import shutil
import subprocess
import sys

from android_release_manifest import compute_version_code, iter_user_facing_changelog_entries
from bump_version import bump_repo_versions, check_repo_versions, validate_semver
from release_manifest import is_stable_semver_tag


def check_plan(root: Path, tag: str) -> str:
    if not is_stable_semver_tag(tag):
        raise ValueError("请传入 vX.Y.Z 格式的正式版本标签")
    version = validate_semver(tag[1:])
    current = check_repo_versions(root)
    if compute_version_code(version) < compute_version_code(current):
        raise ValueError(f"目标版本早于当前版本 {current}")
    notes = (root / "CHANGELOG.md").read_text(encoding="utf-8")
    entries = list(iter_user_facing_changelog_entries(notes))
    if not entries or entries[0]["versionName"] != version or sum(
        entry["versionName"] == version for entry in entries
    ) != 1:
        raise ValueError(f"请在 CHANGELOG.md 顶部提供唯一的 {tag} 用户更新说明")
    return version


def check_site(root: Path, npm: str) -> None:
    for args in (["ci", "--prefer-offline"], ["run", "cf-typegen"], ["test"], ["run", "build"]):
        subprocess.run([npm, *args], cwd=root / "website", check=True)


def prepare(root: Path, tag: str) -> None:
    version = check_plan(root, tag)
    npm = shutil.which("npm.cmd" if os.name == "nt" else "npm")
    if not npm:
        raise ValueError("需要 Node.js 22 和 npm")
    changed = bump_repo_versions(root, version)
    check_repo_versions(root, tag)
    print(f"{tag} 已同步 {len(changed)} 个文件，Android versionCode 为 {compute_version_code(version)}", flush=True)
    for path in changed:
        print(path.relative_to(root).as_posix(), flush=True)

    def check_tools(folder):
        subprocess.run([sys.executable, "-B", "-m", "unittest", "discover", "-s", folder],
                       cwd=root, check=True)

    # 先完成两个离线测试集，失败时不必等待 npm 安装。
    with ThreadPoolExecutor(2) as pool:
        list(pool.map(check_tools, ("scripts", "scripts/docker")))
    check_site(root, npm)
    check_repo_versions(root, tag)
    print(f"{tag} 本地准备完成。请复核官网页面和文件差异，尚未提交或发布。")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("tag", help="已有更新日志的目标正式版本，如 v1.2.3")
    args = parser.parse_args()
    try:
        prepare(Path(__file__).resolve().parents[1], args.tag)
    except (OSError, ValueError, subprocess.CalledProcessError) as exc:
        print(f"准备未通过，{exc}\n请检查本地改动，修正后可重试。", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
