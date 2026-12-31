from contextlib import redirect_stdout
import io
import subprocess
import tempfile
from pathlib import Path
import unittest
from unittest.mock import patch

import prepare_release as prepare


class ReleasePreparationTests(unittest.TestCase):
    def setUp(self):
        self.enterContext(redirect_stdout(io.StringIO()))
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.notes = self.root / "CHANGELOG.md"
        self.entry = "## [v1.2.3] - 2026-12-31\n\n- 修复下载失败。\n\n"
        self.notes.write_text(self.entry, encoding="utf-8")

    @patch.object(prepare, "bump_repo_versions")
    @patch.object(prepare, "check_repo_versions", return_value="1.2.2")
    def test_rejects_wrong_version_or_missing_notes_before_writes(self, check, bump):
        for tag in ("1.2.3", "v1.2.3-rc.1", "v1.2.1", "v1.2.100", "v1.2.4"):
            with self.assertRaises(ValueError):
                prepare.prepare(self.root, tag)
        self.notes.write_text(self.entry * 2, encoding="utf-8")
        with self.assertRaises(ValueError):
            prepare.prepare(self.root, "v1.2.3")
        bump.assert_not_called()

    @patch.object(prepare.shutil, "which", return_value="npm")
    @patch.object(prepare, "bump_repo_versions", return_value=[])
    @patch.object(prepare, "check_repo_versions", return_value="1.2.3")
    def test_repeat_only_runs_local_checks_and_propagates_build_failure(self, check, bump, which):
        with patch.object(prepare.subprocess, "run") as run:
            prepare.prepare(self.root, "v1.2.3")
            calls = [c.args[0] for c in run.call_args_list]
            self.assertEqual([c for c in calls if c[0] == "npm"],
                             [["npm", "ci", "--prefer-offline"], ["npm", "run", "cf-typegen"],
                              ["npm", "test"], ["npm", "run", "build"]])
            self.assertCountEqual([c[-1] for c in calls[:2]], ["scripts", "scripts/docker"])
            self.assertEqual(len(calls), 6)
            self.assertTrue(all(c.kwargs["check"] for c in run.call_args_list))

        def fail_build(cmd, **kwargs):
            if cmd[-1] == "build":
                raise subprocess.CalledProcessError(1, cmd)

        with patch.object(prepare.subprocess, "run", side_effect=fail_build):
            with self.assertRaises(subprocess.CalledProcessError):
                prepare.prepare(self.root, "v1.2.3")
