"""主分支检查复用的反例。所有输入来自离线夹具。"""

import copy
from contextlib import redirect_stderr, redirect_stdout
import io
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import release_ci as ci


class ReleaseCiTests(unittest.TestCase):
    def setUp(self):
        self.enterContext(redirect_stdout(io.StringIO()))
        self.enterContext(redirect_stderr(io.StringIO()))
        self.repo = "example/project"
        self.sha = "a" * 40
        self.workflow = "ci.yml"
        self.run = dict(
            id=100, run_attempt=2, head_sha=self.sha, event="push", head_branch="main",
            path=".github/workflows/ci.yml", repository={"full_name": self.repo},
            head_repository={"full_name": self.repo}, status="completed", conclusion="success",
            html_url="https://example.com/runs/100",
        )
        self.jobs = [
            dict(name=name, run_id=100, run_attempt=2, head_sha=self.sha, head_branch="main",
                 status="completed", conclusion="success",
                 steps=[dict(name=step, status="completed", conclusion="success") for step in steps])
            for name, steps in ci.GATES[self.workflow].items()
        ]

    def check(self, run=None, jobs=None):
        responses = [
            {"workflow_runs": [self.run if run is None else run]},
            {"jobs": self.jobs if jobs is None else jobs},
        ]
        with patch.object(ci, "api", side_effect=responses):
            return ci.verified(self.repo, self.sha, self.workflow)

    def test_retries_one_transient_get_only(self):
        def network_error(text):
            return ci.subprocess.CalledProcessError(1, ["gh"], stderr=text)

        for exc in (network_error("EOF"), network_error("HTTP 502"), ci.subprocess.TimeoutExpired("gh", 25)):
            with patch.object(ci.subprocess, "check_output", side_effect=[exc, "{}"]) as get:
                self.assertEqual(ci.gh_get("repos/example/project"), {})
                self.assertEqual(get.call_count, 2)
                self.assertEqual(get.call_args.args[0], ["gh", "api", "repos/example/project"])
        for error, count in [("HTTP 403", 1), ("gh auth login", 1), ("connection reset", 2)]:
            with patch.object(ci.subprocess, "check_output", side_effect=network_error(error)) as get:
                with self.assertRaises(ci.subprocess.CalledProcessError):
                    ci.gh_get("repos/example/project")
                self.assertEqual(get.call_count, count)

    def test_requires_matching_main_push_and_each_step(self):
        self.assertTrue(self.check())
        for change in [
            {"head_sha": "b" * 40}, {"event": "pull_request"}, {"event": "workflow_dispatch"},
            {"head_branch": "feature"}, {"head_repository": {"full_name": "fork/project"}},
            {"repository": {"full_name": "other/project"}}, {"path": ".github/workflows/other.yml"},
            {"conclusion": "cancelled"}, {"run_attempt": 0},
        ]:
            with self.subTest(change=change):
                self.assertFalse(self.check(run={**self.run, **change}))
        for change in [
            {"steps": []}, {"head_sha": "b" * 40}, {"run_id": 101}, {"run_attempt": 1},
            {"head_branch": "feature"}, {"status": "in_progress"}, {"conclusion": "skipped"},
        ]:
            with self.subTest(change=change):
                self.assertFalse(self.check(jobs=[{**self.jobs[0], **change}, self.jobs[1]]))
        for result in ("skipped", "failure", "cancelled"):
            jobs = copy.deepcopy(self.jobs)
            jobs[0]["steps"][0]["conclusion"] = result
            self.assertFalse(self.check(jobs=jobs))
        self.assertFalse(self.check(jobs=self.jobs[:1]))
        self.assertFalse(self.check(jobs=self.jobs * 2))

    def test_main_failure_blocks(self):
        with self.assertRaises(SystemExit):
            self.check(run={**self.run, "conclusion": "failure"})

    def test_in_progress_is_read_back_after_wait(self):
        responses = [
            {"workflow_runs": [{**self.run, "status": "in_progress", "conclusion": None}]},
            {"workflow_runs": [self.run]}, {"jobs": self.jobs},
        ]
        with patch.object(ci, "api", side_effect=responses), patch.object(ci.subprocess, "run") as wait:
            self.assertTrue(ci.verified(self.repo, self.sha, self.workflow))
            self.assertEqual(wait.call_args.args[0][:4], ["gh", "run", "watch", "100"])

    def test_missing_or_unreadable_runs_never_skip_local_tests(self):
        with tempfile.TemporaryDirectory() as d:
            out = Path(d) / "output"
            env = {"GITHUB_OUTPUT": str(out), "GITHUB_SHA": self.sha, "GITHUB_REPOSITORY": self.repo}
            with patch.dict(os.environ, env), patch("sys.argv", ["check", "ci-android.yml"]):
                with patch.object(ci, "api", side_effect=[{"workflow_runs": []}, OSError(), {}]):
                    for _ in range(3):
                        ci.main()
            self.assertEqual(out.read_text(encoding="utf-8").splitlines(), ["verified=false"] * 3)
