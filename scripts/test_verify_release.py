from contextlib import redirect_stdout
import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from urllib.error import HTTPError

import verify_release as vr


class ReleaseChecks(unittest.TestCase):
    def setUp(self):
        self.enterContext(redirect_stdout(io.StringIO()))
        self.tag, self.version = "v1.2.3", "1.2.3"
        self.names = vr.names(self.version)
        self.assets = {
            name: dict(name=name, size=3, digest="sha256:" + hashlib.sha256(key.encode()).hexdigest())
            for key, name in self.names.items()
        }

    def test_wrong_length_or_corrupted_content_cannot_pass(self):
        record = self.assets[self.names["windows"]]
        digest = record["digest"][7:]
        vr.verify_bytes(record, 3, digest)
        for size, sha in [(2, digest), (3, "0" * 64)]:
            with self.assertRaises(ValueError):
                vr.verify_bytes(record, size, sha)

    def test_tag_push_requires_successful_build_and_promotion_from_same_source(self):
        sha = "a" * 40
        workflow = "release-android.yml"
        run = dict(head_sha=sha, head_branch=self.tag, event="push", id=123, run_attempt=1,
                   path=f".github/workflows/{workflow}", status="completed", conclusion="success",
                   repository={"full_name": vr.REPO}, head_repository={"full_name": vr.REPO})
        build, promote = [
            dict(head_sha=sha, head_branch=self.tag, name=name, run_id=123,
                 status="completed", conclusion="success") for name in ("build", "promote")
        ]

        def check(runs, jobs, *, wait=False):
            replies = [{"workflow_runs": runs}]
            if wait:
                replies.append(run)
            replies.append({"jobs": jobs})
            with patch.object(vr, "RELEASE_JOBS", {workflow: {"build", "promote"}}), \
                    patch.object(vr, "gh_get", side_effect=replies):
                return vr.check_workflows(self.tag, sha, wait=wait)

        self.assertEqual(check([run], [build, promote])[workflow]["attempt"], 1)
        with patch.object(vr.subprocess, "run") as watch:
            check([{**run, "status": "in_progress"}], [build, promote], wait=True)
            self.assertEqual(watch.call_args.args[0][:4], ["gh", "run", "watch", "123"])
        for jobs in ([build], [build, promote, promote], [build, {**promote, "run_id": 124}],
                     [build, {**promote, "conclusion": "skipped"}], [build, {**promote, "head_sha": "b"*40}]):
            with self.assertRaises(ValueError):
                check([run], jobs)
        for runs in ([], [run, run], [{**run, "event": "workflow_dispatch"}],
                     [{**run, "head_branch": "main"}], [{**run, "status": "queued"}],
                     [{**run, "head_repository": {"full_name": "other/repo"}}]):
            with self.assertRaises(ValueError):
                check(runs, [build, promote])

    def test_both_windows_files_required_exactly_once(self):
        lines = [f"{self.assets[name]['digest'][7:]}  {name}"
                 for name in (self.names["windows"], self.names["windows-portable"])]
        vr.check_sums(self.version, "sha256-windows", "\n".join(lines), self.assets)
        for rows in (lines[:1], lines * 2, lines[:1] * 2, lines + ["extra"]):
            with self.assertRaises(ValueError):
                vr.check_sums(self.version, "sha256-windows", "\n".join(rows), self.assets)

    def test_git_android_manifest_can_omit_versioned_sums_but_r2_cannot(self):
        doc = dict(platform="android", versionName=self.version, versionCode=10203,
                   releasePageUrl=f"{vr.GH}/tag/{self.tag}", changelog="更新",
                   recentReleases=[{"versionName": self.version}], minVersionCode=0,
                   downloadUrl=vr.download_url(self.version, "android"),
                   fileSize=3, sha256=self.assets[self.names["android"]]["digest"][7:])
        vr.check_manifest(self.tag, "android", doc, self.assets, r2=False)
        with self.assertRaises(ValueError):
            vr.check_manifest(self.tag, "android", doc, self.assets, r2=True)
        doc["sha256sumsUrl"] = vr.download_url(self.version, "sha256-android")
        vr.check_manifest(self.tag, "android", doc, self.assets, r2=True)
        for change in (dict(versionCode=10204), dict(minVersionCode=10204),
                       dict(downloadUrl="https://example.org/"), dict(versionName="1.2.2")):
            with self.assertRaises(ValueError):
                vr.check_manifest(self.tag, "android", {**doc, **change}, self.assets, r2=True)

    def test_redirect_exact_target_ua_and_no_credential_forwarding(self):
        origin = f"{vr.SITE}/download/android"
        target = vr.download_url(self.version, "android")
        with patch.object(vr.urllib.request, "build_opener") as build:
            response = io.BytesIO(b"ok")
            response.status = 200
            response.headers = {}
            get = build.return_value.open
            get.side_effect = [HTTPError(origin, 302, "redirect", {"Location": target}, None), response]
            raw, _ = vr.request(origin, target=target, headers={"Authorization": "fixture"})
            self.assertEqual(raw, b"ok")
            first, second = [call.args[0] for call in get.call_args_list]
            self.assertEqual([first.full_url, second.full_url], [origin, target])
            self.assertEqual([r.get_header("User-agent") for r in [first, second]], [vr.UA, vr.UA])
            self.assertIsNone(second.get_header("Authorization"))
            get.reset_mock()
            get.side_effect = HTTPError(origin, 302, "redirect", {"Location": target + "?x"}, None)
            with self.assertRaises(ValueError):
                vr.request(origin, target=target)
            get.assert_called_once()

    def test_cdn_binary_is_streamed_once_and_checked_against_github(self):
        key = "windows"
        self.assets[self.names[key]]["digest"] = "sha256:" + hashlib.sha256(b"exe").hexdigest()

        def mock_cdn(url, *, target, method="GET", consume=None):
            self.assertEqual(target, vr.download_url(self.version, key))
            return (b"", {"Content-Length": "3"}) if method == "HEAD" else consume(io.BytesIO(b"exe"))

        with tempfile.TemporaryDirectory() as tmp, patch.object(vr, "request", side_effect=mock_cdn) as call:
            result = vr.download(self.version, key, self.assets, Path(tmp))
            self.assertEqual(result["bytes"], 3)
            self.assertEqual([c.kwargs.get("method", "GET") for c in call.call_args_list], ["HEAD", "GET"])

    def test_oci_mismatched_tag_and_missing_architecture_rejected(self):
        doc = dict(stableTag=self.tag, image=f"ghcr.io/{vr.REPO}",
                   architectures=["linux/amd64", "linux/arm64"])
        index = {"schemaVersion": 2, "mediaType": "application/vnd.oci.image.index.v1+json",
                 "annotations": {"org.opencontainers.image.revision": "a" * 40},
                 "manifests": [{"platform": {"architecture": "amd64", "os": "linux"},
                                "digest": "sha256:" + "b" * 64}]}
        raw = json.dumps(index).encode()
        actual = "sha256:" + hashlib.sha256(raw).hexdigest()

        def response(url, **kwargs):
            if "/token?" in url:
                return b'{"token":"fixture"}', {}
            return raw, {"Docker-Content-Digest": actual}

        with patch.object(vr, "request", side_effect=response):
            for digest, reason in [(actual, "架构不齐"), ("sha256:" + "c" * 64, "摘要不符")]:
                with self.assertRaisesRegex(ValueError, reason):
                    vr.check_images(self.version, "a" * 40, {**doc, "digest": digest})
