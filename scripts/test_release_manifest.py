import hashlib
import json
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from release_manifest import (
    build_docker_manifest,
    build_windows_manifest,
    canonical_windows_installer_signing_message,
    check_immutable_sha256_match,
    check_promotion_guard,
    compare_semver,
    derive_ed25519_public_key_b64,
    ed25519_sign_bytes,
    ed25519_verify_bytes,
    is_stable_semver_tag,
    resolve_effective_min_version_code,
    sign_windows_installer_file,
    store_immutable_r2_asset,
)


class ReleaseManifestTests(unittest.TestCase):
    def test_stable_tag_and_semver_order(self):
        self.assertTrue(is_stable_semver_tag("v0.9.11"))
        for tag in ("v0.9.11-rc.1", "v01.9.11", "v1.2.3\n", "1.2.3", "main"):
            self.assertFalse(is_stable_semver_tag(tag), tag)
        self.assertEqual(compare_semver("v0.9.10", "0.9.9"), 1)
        self.assertEqual(compare_semver("v0.9.10-rc.9", "0.9.10-rc.10"), -1)
        self.assertEqual(compare_semver("0.9.10", "0.9.10-rc.1"), 1)

    def test_promotion_and_mandatory_threshold(self):
        current = {"versionName": "0.9.11", "versionCode": 911, "minVersionCode": 905}
        self.assertEqual(check_promotion_guard("0.9.10", current), "skip_older")
        self.assertEqual(check_promotion_guard("0.9.10", current, allow_rollback=True), "promote")
        self.assertEqual(check_promotion_guard("v0.9.11", current), "idempotent")
        self.assertEqual(check_promotion_guard("0.9.12", current), "promote")
        self.assertEqual(check_promotion_guard("0.9.12", None), "promote")
        with self.assertRaises(ValueError):
            check_promotion_guard("0.9.12", {})
        self.assertEqual(resolve_effective_min_version_code("0.9.11", 0, current), 905)
        self.assertEqual(resolve_effective_min_version_code("0.9.11", 910, current), 910)
        self.assertEqual(resolve_effective_min_version_code("0.9.12", 0, current), 0)
        self.assertEqual(resolve_effective_min_version_code("0.9.11", 0, current, allow_lower=True), 0)
        for invalid in (True, -1, 912):
            with self.assertRaises(ValueError):
                resolve_effective_min_version_code("0.9.11", invalid, current)

    def test_immutable_hash(self):
        sha = "a" * 64
        self.assertEqual(check_immutable_sha256_match(None, sha), "upload")
        self.assertEqual(check_immutable_sha256_match(sha, sha), "skip_identical")
        for invalid in ("b" * 64, "", "null"):
            with self.assertRaises(ValueError):
                check_immutable_sha256_match(invalid, sha)

    def test_r2_immutable_put_is_conditional_and_checks_metadata_and_length(self):
        with TemporaryDirectory() as tmp:
            path = Path(tmp) / "app.zip"
            path.write_bytes(b"abc")
            sha = hashlib.sha256(b"abc").hexdigest()
            head = {"Metadata": {"sha256": sha}, "ContentLength": 3}
            with patch("release_manifest._r2", side_effect=[None, {}, head]) as r2:
                self.assertEqual(store_immutable_r2_asset("windows/releases/app.zip", path, "application/zip"), "upload")
            self.assertEqual([call.args[0] for call in r2.call_args_list], ["head-object", "put-object", "head-object"])
            put = r2.call_args_list[1].args
            self.assertEqual(put[put.index("--if-none-match") + 1], "*")
            self.assertEqual(put[put.index("--metadata") + 1], f"sha256={sha}")
            with patch("release_manifest._r2", side_effect=[head, head]):
                self.assertEqual(store_immutable_r2_asset("windows/releases/app.zip", path, "application/zip"), "skip_identical")
            with patch("release_manifest._r2", side_effect=[None, {}, head | {"ContentLength": 2}]):
                with self.assertRaises(ValueError):
                    store_immutable_r2_asset("windows/releases/app.zip", path, "application/zip")
            with patch("release_manifest._r2", return_value=head | {"Metadata": {"sha256": "a" * 64}}) as r2:
                with self.assertRaises(ValueError):
                    store_immutable_r2_asset("windows/releases/app.zip", path, "application/zip")
                self.assertEqual(r2.call_count, 1)

    def test_legacy_r2_asset_verifies_unchanged_etag_during_hash_check(self):
        with TemporaryDirectory() as tmp:
            path = Path(tmp) / "app.apk"
            path.write_bytes(b"abc")
            head = {"ETag": '"original"', "ContentLength": 3}

            def request(operation, key, *options, missing_ok=False):
                if operation == "get-object":
                    self.assertEqual(options[:2], ("--if-match", head["ETag"]))
                    Path(options[-1]).write_bytes(b"abc")
                    return head
                return head if missing_ok else head | {"ETag": '"replaced"'}

            with patch("release_manifest._r2", side_effect=request):
                with self.assertRaisesRegex(ValueError, "HEAD"):
                    store_immutable_r2_asset("android/releases/app.apk", path, "application/octet-stream")

    def test_windows_manifest_includes_versioned_r2_keys_and_github_fallbacks(self):
        with TemporaryDirectory() as tmp:
            files = [Path(tmp) / name for name in ("setup.exe", "portable.zip", "SHA256SUMS-windows.txt")]
            for path in files:
                path.write_bytes(path.name.encode())
            for base_url in (None, "https://dl.example.com/"):
                manifest = build_windows_manifest(
                    installer_path=files[0], portable_path=files[1], sha256sums_path=files[2],
                    version_name="0.9.11", base_url=base_url, github_repo="owner/repo", tag="v0.9.11",
                    changelog="说明", recent_releases=[],
                )
                self.assertEqual((manifest["schemaVersion"], manifest["platform"]), (1, "windows"))
                self.assertEqual(manifest["minVersionName"], "")
                for (key, asset), path in zip(manifest["assets"].items(), files):
                    self.assertEqual(asset["filename"], path.name)
                    self.assertEqual(asset["fallbackUrl"], f"https://github.com/owner/repo/releases/download/v0.9.11/{path.name}")
                    r2_name = "SHA256SUMS-windows-0.9.11.txt" if key == "sha256sums" else path.name
                    download = f"https://dl.example.com/windows/releases/{r2_name}" if base_url else asset["fallbackUrl"]
                    self.assertEqual(asset["downloadUrl"], download)
                    if key != "sha256sums":
                        self.assertEqual(asset["fileSize"], path.stat().st_size)
                        self.assertEqual(asset["sha256"], hashlib.sha256(path.read_bytes()).hexdigest())

    def test_docker_manifest_requires_valid_digest_and_both_architectures(self):
        args = dict(
            version_name="0.9.11", image="ghcr.io/owner/repo", stable_tag="v0.9.11",
            digest="sha256:" + "a" * 64, architectures=["linux/amd64", "linux/arm64"],
            release_page_url="https://github.com/owner/repo/releases/tag/v0.9.11",
            changelog="说明", recent_releases=[{"versionName": "0.9.11", "versionCode": 911, "changelog": "旧记录"}],
        )
        manifest = build_docker_manifest(**args)
        self.assertEqual((manifest["schemaVersion"], manifest["platform"]), (1, "docker"))
        self.assertEqual(manifest["digest"], args["digest"])
        self.assertEqual(manifest["architectures"], args["architectures"])
        self.assertEqual(manifest["recentReleases"], [{"versionName": "0.9.11", "publishedAt": "", "changelog": "旧记录"}])
        for key, invalid in (("digest", "sha256:abc"), ("architectures", ["linux/amd64"]), ("stable_tag", "v0.9.10")):
            with self.assertRaises(ValueError):
                build_docker_manifest(**(args | {key: invalid}))

    def test_promotion_cli_rejects_newer_remote_tag_even_without_r2(self):
        with TemporaryDirectory() as tmp:
            tags = Path(tmp) / "tags.txt"
            tags.write_text("0\trefs/tags/v0.9.9\n0\trefs/tags/v0.9.11\n0\trefs/tags/v0.9.12-rc.1\n")
            cmd = [
                sys.executable, str(Path(__file__).with_name("release_manifest.py")),
                "--check-promotion", "--version-name", "0.9.10", "--git-tags-file", str(tags),
            ]
            result = subprocess.run(cmd, text=True, capture_output=True, check=True)
            self.assertEqual(result.stdout.strip(), "skip_older")

    def test_docker_cli_reuses_user_facing_changelog(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            changelog = root / "CHANGELOG.md"
            changelog.write_text(
                "## [v0.9.101] - 2026-12-07\n\n### Fixed\n- Future\n\n"
                "## [v0.9.100] - 2026-12-06\n\n### Fixed\n- Improved updates\n",
                encoding="utf-8",
            )
            output = root / "latest.json"
            subprocess.run([
                sys.executable, str(Path(__file__).with_name("release_manifest.py")),
                "--build-docker-manifest", "--tag", "v0.9.100", "--version-name", "0.9.100",
                "--github-repo", "owner/repo", "--image", "ghcr.io/owner/repo",
                "--digest", "sha256:" + "a" * 64, "--architectures", "linux/amd64", "linux/arm64",
                "--changelog-md", str(changelog), "--output", str(output),
            ], text=True, capture_output=True, check=True)
            manifest = json.loads(output.read_bytes())
            self.assertIn("Improved updates", manifest["changelog"])
            self.assertEqual([item["versionName"] for item in manifest["recentReleases"]], ["0.9.100"])

    def test_ed25519_matches_rfc8032_vectors_and_signs_windows_manifest(self):
        import base64

        # Official RFC 8032 Section 7.1 TEST 1 (empty message) & TEST 2 (0x72)
        seed1_hex = "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"
        pub1_hex = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"
        sig1_hex = (
            "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155"
            "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b"
        )
        pub1_b64 = derive_ed25519_public_key_b64(seed1_hex)
        self.assertEqual(base64.b64decode(pub1_b64).hex(), pub1_hex)
        sig1_b64 = ed25519_sign_bytes(seed1_hex, b"")
        self.assertEqual(base64.b64decode(sig1_b64).hex(), sig1_hex)
        self.assertTrue(ed25519_verify_bytes(pub1_b64, sig1_b64, b""))
        self.assertFalse(ed25519_verify_bytes(pub1_b64, sig1_b64, b"x"))

        # PKCS#8 PEM format round-trip + Windows installer canonical message
        pkcs8_der = bytes.fromhex("302e020100300506032b657004220420") + bytes.fromhex(seed1_hex)
        pem = (
            "-----BEGIN PRIVATE KEY-----\n"
            + base64.b64encode(pkcs8_der).decode("ascii")
            + "\n-----END PRIVATE KEY-----\n"
        )
        self.assertEqual(derive_ed25519_public_key_b64(pem), pub1_b64)
        with TemporaryDirectory() as tmp:
            installer = Path(tmp) / "Flame.Contractor_0.9.11_x64-setup.exe"
            portable = Path(tmp) / "FlameContractor-0.9.11-windows-x64-portable.zip"
            sums = Path(tmp) / "SHA256SUMS-windows.txt"
            installer.write_bytes(b"installer-binary")
            portable.write_bytes(b"portable-zip")
            sums.write_bytes(b"sums")
            sig_b64 = sign_windows_installer_file(pem, "0.9.11", installer)
            manifest = build_windows_manifest(
                installer_path=installer,
                portable_path=portable,
                sha256sums_path=sums,
                version_name="0.9.11",
                base_url="https://dl.20190415.cloud",
                github_repo="oinzc/flame-contractor",
                tag="v0.9.11",
                changelog="测试签名",
                recent_releases=[],
                installer_signature=sig_b64,
            )
            inst_asset = manifest["assets"]["installer"]
            self.assertEqual(inst_asset["signature"], sig_b64)
            msg = canonical_windows_installer_signing_message(
                "0.9.11", inst_asset["filename"], inst_asset["fileSize"], inst_asset["sha256"]
            )
            self.assertTrue(ed25519_verify_bytes(pub1_b64, sig_b64, msg))
