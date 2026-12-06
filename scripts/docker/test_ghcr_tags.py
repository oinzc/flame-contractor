from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest

from ghcr_tags import compute_ghcr_metadata


class GhcrTagsTests(unittest.TestCase):
    def test_only_stable_tags_qualify_for_latest_promotion(self):
        image = "ghcr.io/oinzc/flame-contractor"
        tags_by_ref = {
            "refs/heads/main": (["edge"], None),
            "refs/tags/v0.9.11": (["v0.9.11", "0.9.11"], "0.9.11"),
            "refs/tags/v0.9.11-rc.1": (["v0.9.11-rc.1", "0.9.11-rc.1"], None),
            "refs/tags/v00.9.11": (["v00.9.11"], None),
        }
        for ref, (tags, version) in tags_by_ref.items():
            with self.subTest(ref=ref):
                meta = compute_ghcr_metadata("oinzc/Flame-Contractor", ref, "abcdef1234567")
                self.assertEqual(meta["tags"], [f"{image}:{tag}" for tag in ["sha-abcdef1", *tags]])
                self.assertEqual(meta["stable_version"], version)
                self.assertIs(meta["promote_latest"], version is not None)

    def test_cli_writes_lowercase_boolean_and_stable_version(self):
        with TemporaryDirectory() as tmp:
            output = Path(tmp) / "output"
            subprocess.run([
                sys.executable, str(Path(__file__).with_name("ghcr_tags.py")),
                "--repository", "owner/repo", "--ref", "refs/tags/v1.0.1",
                "--sha", "abcdef1234567", "--github-output", str(output),
            ], check=True)
            self.assertIn("promote_latest=true\nstable_version=1.0.1\n", output.read_text())
