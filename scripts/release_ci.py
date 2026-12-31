"""只复用同一仓库、同一 SHA 对应的 main 推送检查，缺少证据时在当前作业重测。"""

from __future__ import annotations

import argparse
import json
import os
import re
import subprocess
import sys
from pathlib import Path

# 作业或步骤改名时必须同步这里。名称对不上只会多跑一遍，不会跳过检查。
GATES = {
    "ci.yml": {
        "后端测试": {"安装依赖", "pytest"},
        "前端构建": {"安装依赖", "领域逻辑单测", "类型检查与打包"},
    },
    "ci-android.yml": {
        "Android 契约校验、单测、Lint 与 Debug APK 构建": {
            "运行选择器同步校验、单元测试、Lint 与 Debug 构建"
        },
    },
}


def gh_get(path: str, *, timeout: int = 25) -> dict:
    """仅对 GitHub GET 的瞬断或 5xx 重试一次，鉴权或权限错误原样上报。"""
    for attempt in range(2):
        try:
            raw = subprocess.check_output(["gh", "api", path], timeout=timeout,
                                          encoding="utf-8", stderr=subprocess.PIPE)
            return json.loads(raw)
        except subprocess.TimeoutExpired:
            if attempt:
                raise
        except subprocess.CalledProcessError as exc:
            message = exc.stderr or ""
            if attempt or not re.search(
                r"\bEOF\b|timed? ?out|connection reset|TLS handshake timeout|HTTP 5\d\d", message, re.I
            ):
                print(message.strip(), file=sys.stderr)
                raise
        print("GitHub 读取暂时中断，重试一次", file=sys.stderr)


def api(repo: str, path: str) -> dict:
    return gh_get(f"repos/{repo}/actions/{path}")


def find_run(repo: str, sha: str, workflow: str) -> dict | None:
    result = api(repo, f"workflows/{workflow}/runs?event=push&branch=main&head_sha={sha}&per_page=1")
    runs = result["workflow_runs"]
    if not runs:
        return None
    run = runs[0]
    if (
        run["event"] == "push"
        and run["path"] == f".github/workflows/{workflow}"
        and run["repository"]["full_name"] == run["head_repository"]["full_name"] == repo
        and run["head_sha"] == sha
        and run["head_branch"] == "main"
        and isinstance(run["id"], int) and run["id"] > 0
        and isinstance(run["run_attempt"], int) and run["run_attempt"] > 0
    ):
        return run
    return None


def passed(record: dict) -> bool:
    return record.get("status") == "completed" and record.get("conclusion") == "success"


def verified(repo: str, sha: str, workflow: str) -> bool:
    if workflow not in GATES or not re.fullmatch(r"[a-f0-9]{40}", sha):
        return False
    run = find_run(repo, sha, workflow)
    if run and run["status"] in {"queued", "pending", "in_progress", "waiting", "requested"}:
        # main 的 CI 与镜像工作流并发触发。只等这一个运行，不等待缺失的检查。
        subprocess.run(
            ["gh", "run", "watch", str(run["id"]), "--repo", repo, "--compact",
             "--interval", "10", "--exit-status"],
            timeout=600, check=False, stdout=subprocess.DEVNULL,
        )
        run = find_run(repo, sha, workflow)
    if not run:
        return False
    if not passed(run):
        if run["conclusion"] in {"failure", "timed_out", "action_required"}:
            raise SystemExit(f"主分支检查未通过，停止发布：{run['html_url']}")
        return False

    run_id, attempt = run["id"], run["run_attempt"]
    jobs = api(repo, f"runs/{run_id}/attempts/{attempt}/jobs?per_page=100")["jobs"]
    for name, required in GATES[workflow].items():
        matches = [job for job in jobs if job["name"] == name]
        if len(matches) != 1:
            return False
        job = matches[0]
        if not (
            passed(job) and job["head_sha"] == sha and job["head_branch"] == "main"
            and job["run_id"] == run_id and job["run_attempt"] == attempt
        ):
            return False
        for step in required:
            found = [s for s in job["steps"] if s["name"] == step]
            if len(found) != 1 or not passed(found[0]):
                return False
    print(f"复用 {sha} 的检查结果 {run['html_url']}，第 {attempt} 次运行")
    return True


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("workflow", choices=GATES)
    args = parser.parse_args()
    try:
        ok = verified(os.environ["GITHUB_REPOSITORY"], os.environ["GITHUB_SHA"], args.workflow)
    except (OSError, subprocess.SubprocessError, ValueError, KeyError, TypeError, AttributeError) as exc:
        print(f"无法核实主分支检查（{type(exc).__name__}），切换到完整本地检查")
        ok = False
    if not ok:
        print("在当前作业运行完整检查")
    with Path(os.environ["GITHUB_OUTPUT"]).open("a", encoding="utf-8") as file:
        print(f"verified={str(ok).lower()}", file=file)


if __name__ == "__main__":
    main()
