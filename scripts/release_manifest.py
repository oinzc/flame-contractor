"""多端发版清单、稳定指针与不可变 R2 产物工具（纯 Python 标准库）。"""

from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory
from typing import Literal
from urllib.parse import quote

if __package__:
    from . import android_release_manifest as android
else:
    import android_release_manifest as android

_SEMVER = re.compile(android.SEMVER_WITH_OPTIONAL_V_RE.pattern, re.ASCII)
_SHA256 = re.compile(r"[0-9a-f]{64}")
_ARCHITECTURES = {"linux/amd64", "linux/arm64"}

# ---- RFC 8032 Ed25519（纯 Python 标准库，零外部依赖，与 Rust ed25519-dalek 逐字节兼容） ----
_ED25519_P = (1 << 255) - 19
_ED25519_L = (1 << 252) + 27742317777372353535851937790883648493
_ED25519_D = (-121665 * pow(121666, _ED25519_P - 2, _ED25519_P)) % _ED25519_P
_ED25519_I = pow(2, (_ED25519_P - 1) // 4, _ED25519_P)
_ED25519_BY = (4 * pow(5, _ED25519_P - 2, _ED25519_P)) % _ED25519_P


def _ed25519_xrecover(y: int) -> int:
    xx = (y * y - 1) * pow(_ED25519_D * y * y + 1, _ED25519_P - 2, _ED25519_P) % _ED25519_P
    x = pow(xx, (_ED25519_P + 3) // 8, _ED25519_P)
    if (x * x - xx) % _ED25519_P != 0:
        x = (x * _ED25519_I) % _ED25519_P
    if x % 2 != 0:
        x = _ED25519_P - x
    return x


_ED25519_BX = _ed25519_xrecover(_ED25519_BY)
_ED25519_B = (_ED25519_BX % _ED25519_P, _ED25519_BY % _ED25519_P, 1, (_ED25519_BX * _ED25519_BY) % _ED25519_P)


def _ed25519_point_add(p1: tuple[int, int, int, int], p2: tuple[int, int, int, int]) -> tuple[int, int, int, int]:
    x1, y1, z1, t1 = p1
    x2, y2, z2, t2 = p2
    a = ((y1 - x1) * (y2 - x2)) % _ED25519_P
    b = ((y1 + x1) * (y2 + x2)) % _ED25519_P
    c = (2 * _ED25519_D * t1 * t2) % _ED25519_P
    d = (2 * z1 * z2) % _ED25519_P
    e = (b - a) % _ED25519_P
    f = (d - c) % _ED25519_P
    g = (d + c) % _ED25519_P
    h = (b + a) % _ED25519_P
    return (e * f) % _ED25519_P, (g * h) % _ED25519_P, (f * g) % _ED25519_P, (e * h) % _ED25519_P


def _ed25519_scalar_mult(s: int, pt: tuple[int, int, int, int]) -> tuple[int, int, int, int]:
    acc = (0, 1, 1, 0)
    cur = pt
    k = s
    while k > 0:
        if k & 1:
            acc = _ed25519_point_add(acc, cur)
        cur = _ed25519_point_add(cur, cur)
        k >>= 1
    return acc


def _ed25519_encode_point(pt: tuple[int, int, int, int]) -> bytes:
    x, y, z, _ = pt
    z_inv = pow(z, _ED25519_P - 2, _ED25519_P)
    ax = (x * z_inv) % _ED25519_P
    ay = (y * z_inv) % _ED25519_P
    out = bytearray(ay.to_bytes(32, "little"))
    if ax & 1:
        out[31] |= 0x80
    return bytes(out)


def _ed25519_decode_point(raw: bytes) -> tuple[int, int, int, int]:
    if len(raw) != 32:
        raise ValueError("Ed25519 公钥/点编码长度必须为 32 字节")
    sign = (raw[31] >> 7) & 1
    y = int.from_bytes(raw, "little") & ((1 << 255) - 1)
    if y >= _ED25519_P:
        raise ValueError("Ed25519 点坐标超出有限域范围")
    u = (y * y - 1) % _ED25519_P
    v = (_ED25519_D * y * y + 1) % _ED25519_P
    v3 = (v * v * v) % _ED25519_P
    v7 = (v3 * v3 * v) % _ED25519_P
    x = (u * v3 * pow((u * v7) % _ED25519_P, (_ED25519_P - 5) // 8, _ED25519_P)) % _ED25519_P
    if (v * x * x) % _ED25519_P != u:
        if (v * x * x) % _ED25519_P == (-u) % _ED25519_P:
            x = (x * _ED25519_I) % _ED25519_P
        else:
            raise ValueError("无效的 Ed25519 曲线点")
    if x == 0 and sign == 1:
        raise ValueError("无效的 Ed25519 点符号位")
    if (x & 1) != sign:
        x = _ED25519_P - x
    return x, y, 1, (x * y) % _ED25519_P


def _ed25519_clamp_secret(seed: bytes) -> tuple[int, bytes]:
    if len(seed) != 32:
        raise ValueError("Ed25519 私钥种子必须为 32 字节")
    digest = hashlib.sha512(seed).digest()
    a_bytes = bytearray(digest[:32])
    a_bytes[0] &= 248
    a_bytes[31] &= 127
    a_bytes[31] |= 64
    return int.from_bytes(a_bytes, "little"), digest[32:]


def parse_ed25519_private_seed(raw_key: str) -> bytes:
    """支持标准 PKCS#8 Ed25519 PEM 或 32 字节 Base64/Hex 原始种子。"""
    cleaned = (raw_key or "").strip()
    if not cleaned:
        raise ValueError("Ed25519 私钥不能为空")
    if "BEGIN PRIVATE KEY" in cleaned:
        body = "".join(
            line.strip()
            for line in cleaned.splitlines()
            if line.strip() and not line.strip().startswith("-----")
        )
        der = base64.b64decode(body)
        # RFC 8410 Ed25519 PKCS#8 DER 前缀: 30 2e 02 01 00 30 05 06 03 2b 65 70 04 22 04 20 + 32-byte seed
        prefix = bytes.fromhex("302e020100300506032b657004220420")
        if len(der) == 48 and der.startswith(prefix):
            return der[16:]
        raise ValueError("不支持的 PKCS#8 Ed25519 PEM 格式（需无口令 PKCS#8 Ed25519 私钥）")
    if re.fullmatch(r"[0-9a-fA-F]{64}", cleaned):
        return bytes.fromhex(cleaned)
    raw = base64.b64decode(cleaned)
    if len(raw) == 32:
        return raw
    if len(raw) == 64:
        return raw[:32]
    raise ValueError("Ed25519 私钥须为 PKCS#8 PEM 或 32 字节 Base64/Hex 种子")


def derive_ed25519_public_key_b64(raw_private_key: str) -> str:
    seed = parse_ed25519_private_seed(raw_private_key)
    scalar, _ = _ed25519_clamp_secret(seed)
    pub_bytes = _ed25519_encode_point(_ed25519_scalar_mult(scalar, _ED25519_B))
    return base64.b64encode(pub_bytes).decode("ascii")


def ed25519_sign_bytes(raw_private_key: str, message: bytes) -> str:
    seed = parse_ed25519_private_seed(raw_private_key)
    scalar, prefix = _ed25519_clamp_secret(seed)
    pub_bytes = _ed25519_encode_point(_ed25519_scalar_mult(scalar, _ED25519_B))
    r = int.from_bytes(hashlib.sha512(prefix + message).digest(), "little") % _ED25519_L
    r_encoded = _ed25519_encode_point(_ed25519_scalar_mult(r, _ED25519_B))
    k = int.from_bytes(hashlib.sha512(r_encoded + pub_bytes + message).digest(), "little") % _ED25519_L
    s = (r + k * scalar) % _ED25519_L
    return base64.b64encode(r_encoded + s.to_bytes(32, "little")).decode("ascii")


def ed25519_verify_bytes(public_key_b64: str, signature_b64: str, message: bytes) -> bool:
    try:
        pub_bytes = base64.b64decode(public_key_b64.strip())
        sig_bytes = base64.b64decode(signature_b64.strip())
        if len(pub_bytes) != 32 or len(sig_bytes) != 64:
            return False
        pub_pt = _ed25519_decode_point(pub_bytes)
        r_bytes = sig_bytes[:32]
        r_pt = _ed25519_decode_point(r_bytes)
        s = int.from_bytes(sig_bytes[32:], "little")
        if s >= _ED25519_L:
            return False
        k = int.from_bytes(hashlib.sha512(r_bytes + pub_bytes + message).digest(), "little") % _ED25519_L
        lhs = _ed25519_encode_point(_ed25519_scalar_mult(s, _ED25519_B))
        rhs = _ed25519_encode_point(_ed25519_point_add(r_pt, _ed25519_scalar_mult(k, pub_pt)))
        return lhs == rhs
    except Exception:
        return False


def canonical_windows_installer_signing_message(
    version_name: str, filename: str, file_size: int, sha256_hex: str,
) -> bytes:
    clean_ver = version_name.strip().removeprefix("v")
    clean_sha = sha256_hex.strip().lower()
    return f"flame-windows-installer-v1\n{clean_ver}\n{filename}\n{int(file_size)}\n{clean_sha}\n".encode("utf-8")


def sign_windows_installer_file(raw_private_key: str, version_name: str, installer_path: Path) -> str:
    if not installer_path.is_file():
        raise FileNotFoundError(installer_path)
    sha, size = android.compute_file_sha256_and_size(installer_path)
    msg = canonical_windows_installer_signing_message(version_name, installer_path.name, size, sha)
    return ed25519_sign_bytes(raw_private_key, msg)


def is_stable_semver_tag(tag: str) -> bool:
    match = _SEMVER.fullmatch(tag) if isinstance(tag, str) else None
    return bool(match and tag.startswith("v") and match.group(4) is None)


def _semver_key(version: str) -> tuple:
    match = _SEMVER.fullmatch(version) if isinstance(version, str) else None
    if match is None:
        raise ValueError(f"非法 SemVer 版本号：{version!r}")
    prerelease = match.group(4)
    identifiers = tuple(
        (0, int(part)) if part.isdigit() else (1, part)
        for part in prerelease.split(".")
    ) if prerelease else ()
    return int(match.group(1)), int(match.group(2)), int(match.group(3)), prerelease is None, identifiers


def compare_semver(left: str, right: str) -> int:
    left_key, right_key = _semver_key(left), _semver_key(right)
    return (left_key > right_key) - (left_key < right_key)


def check_promotion_guard(
    target_version: str, existing_manifest: dict | None, *, allow_rollback: bool = False,
) -> Literal["promote", "idempotent", "skip_older"]:
    _semver_key(target_version)
    if existing_manifest is None:
        return "promote"
    if not isinstance(existing_manifest, dict):
        raise ValueError("现行清单必须为 JSON 对象")
    order = compare_semver(target_version, existing_manifest.get("versionName"))
    if order == 0:
        return "idempotent"
    if order < 0 and not allow_rollback:
        return "skip_older"
    return "promote"


def resolve_effective_min_version_code(
    target_version: str,
    requested_min: int,
    existing_manifest: dict | None,
    *,
    allow_lower: bool = False,
    version_code: int | None = None,
) -> int:
    limit = android.compute_version_code(target_version) if version_code is None else version_code

    def validate_min(value: object) -> int:
        if type(value) is not int or not 0 <= value <= limit:
            raise ValueError(f"minVersionCode 必须为 0..{limit} 的整数，实际为 {value!r}")
        return value

    minimum = validate_min(requested_min)
    if not allow_lower and check_promotion_guard(target_version, existing_manifest) == "idempotent":
        minimum = max(minimum, validate_min(existing_manifest.get("minVersionCode", 0)))
    return minimum


def check_immutable_sha256_match(
    existing_sha256: str | None, new_sha256: str,
) -> Literal["upload", "skip_identical"]:
    if not isinstance(new_sha256, str) or not _SHA256.fullmatch(new_sha256):
        raise ValueError(f"非法 SHA-256：{new_sha256!r}")
    if existing_sha256 is None:
        return "upload"
    if existing_sha256 != new_sha256:
        raise ValueError(f"不可变产物 SHA-256 冲突：远端 {existing_sha256!r}，本地 {new_sha256}")
    return "skip_identical"


def _release_fields(
    platform: str, version_name: str, release_page_url: str, changelog: str,
    recent_releases: list[dict], published_at: str | None,
) -> dict:
    version_limit = _semver_key(version_name)
    history: dict[tuple, dict] = {}
    for item in recent_releases:
        entry = android.normalize_recent_release(item)
        version = _semver_key(entry["versionName"])
        if version <= version_limit and entry["changelog"]:
            history.setdefault(version, entry)
    sorted_versions = sorted(history, reverse=True)[:android.MAX_RECENT_RELEASES_LIMIT]
    return {
        "schemaVersion": 1,
        "platform": platform,
        "versionName": version_name.removeprefix("v"),
        "publishedAt": android._validate_published_at(published_at),
        "releasePageUrl": android.validate_https_url(release_page_url, field_name="releasePageUrl"),
        "changelog": changelog,
        "recentReleases": [history[version] for version in sorted_versions],
    }


def build_windows_manifest(
    *, installer_path: Path, portable_path: Path, sha256sums_path: Path, version_name: str,
    base_url: str | None, github_repo: str, tag: str, changelog: str,
    recent_releases: list[dict], published_at: str | None = None,
    installer_signature: str | None = None,
) -> dict:
    version = version_name.removeprefix("v")
    if tag != f"v{version}":
        raise ValueError("Windows tag 与 versionName 不一致")
    release_base = f"https://github.com/{github_repo}/releases"
    result = _release_fields(
        "windows", version, f"{release_base}/tag/{tag}", changelog, recent_releases, published_at,
    )
    assets = {}
    for key, path in (
        ("installer", installer_path), ("portable", portable_path), ("sha256sums", sha256sums_path),
    ):
        if not path.is_file():
            raise FileNotFoundError(path)
        filename = quote(path.name, safe="")
        fallback = f"{release_base}/download/{tag}/{filename}"
        object_name = f"SHA256SUMS-windows-{version}.txt" if key == "sha256sums" else filename
        asset = {
            "filename": path.name,
            "downloadUrl": android.build_download_url(
                base_url=base_url, apk_object_key=f"windows/releases/{object_name}",
            ) if base_url else fallback,
            "fallbackUrl": fallback,
        }
        if key != "sha256sums":
            asset["sha256"], asset["fileSize"] = android.compute_file_sha256_and_size(path)
        if key == "installer" and installer_signature:
            cleaned_sig = installer_signature.strip()
            if len(base64.b64decode(cleaned_sig)) != 64:
                raise ValueError("installer signature 必须为 64 字节 Ed25519 Base64 签名")
            asset["signature"] = cleaned_sig
        assets[key] = asset
    return {**result, "minVersionName": "", "assets": assets}


def build_docker_manifest(
    *, version_name: str, image: str, stable_tag: str, digest: str, architectures: list[str],
    release_page_url: str, changelog: str, recent_releases: list[dict],
    published_at: str | None = None,
) -> dict:
    if not is_stable_semver_tag(stable_tag) or stable_tag != f"v{version_name.removeprefix('v')}":
        raise ValueError("Docker stableTag 必须为与 versionName 一致的正式标签")
    if not re.fullmatch(r"sha256:[0-9a-f]{64}", digest):
        raise ValueError(f"无效的 OCI index digest：{digest!r}")
    if not _ARCHITECTURES.issubset(architectures):
        raise ValueError("镜像必须同时包含 linux/amd64 与 linux/arm64")
    return {
        **_release_fields("docker", version_name, release_page_url, changelog, recent_releases, published_at),
        "image": image,
        "stableTag": stable_tag,
        "digest": digest,
        "architectures": list(dict.fromkeys(architectures)),
    }


def load_manifest(path: Path | None) -> dict | None:
    if path is None:
        return None
    manifest = json.loads(path.read_bytes())
    if not isinstance(manifest, dict):
        raise ValueError(f"现行清单必须为 JSON 对象：{path}")
    return manifest


def _r2(operation: str, key: str, *options: str, missing_ok: bool = False) -> dict | None:
    endpoint = f"https://{os.environ['CF_R2_ACCOUNT_ID']}.r2.cloudflarestorage.com"
    result = subprocess.run(
        ["aws", "s3api", operation, "--bucket", os.environ["CF_R2_BUCKET"], "--key", key,
         "--endpoint-url", endpoint, "--no-cli-pager", "--output", "json", *options],
        capture_output=True, text=True, encoding="utf-8",
    )
    if result.returncode:
        if missing_ok and re.search(
            r"\((?:404|NotFound|NoSuchKey)\) when calling the (?:HeadObject|GetObject) operation",
            result.stderr,
        ):
            return None
        raise ValueError(f"R2 {operation} {key} 失败：{result.stderr.strip()}")
    return json.loads(result.stdout or "{}")


def store_immutable_r2_asset(key: str, artifact: Path, content_type: str) -> str:
    sha, size = android.compute_file_sha256_and_size(artifact)
    head = _r2("head-object", key, missing_ok=True)
    existing_sha = None
    legacy_etag = None
    if head is not None:
        existing_sha = head.get("Metadata", {}).get("sha256")
        if existing_sha is None:
            # 早期 APK 没有自定义元数据，从存储源站读取已存在的字节核对。
            legacy_etag = head["ETag"]
            with TemporaryDirectory() as tmp:
                original = Path(tmp) / "existing"
                _r2("get-object", key, "--if-match", legacy_etag, str(original))
                existing_sha, _ = android.compute_file_sha256_and_size(original)
    action = check_immutable_sha256_match(existing_sha, sha)
    if action == "upload":
        _r2(
            "put-object", key, "--body", str(artifact), "--if-none-match", "*",
            "--content-type", content_type, "--cache-control", "public, max-age=31536000, immutable",
            "--metadata", f"sha256={sha}",
        )

    verified = _r2("head-object", key)
    verified_sha = verified.get("Metadata", {}).get("sha256")
    if legacy_etag is not None and verified.get("ETag") == legacy_etag and verified_sha is None:
        verified_sha = existing_sha
    if verified.get("ContentLength") != size or verified_sha != sha:
        raise ValueError(f"R2 HEAD 校验失败（Content-Length 或 SHA-256 不一致）：{key}")
    return action


def _etag_path(path: Path) -> Path:
    return path.with_name(f"{path.name}.etag")


def _fetch_r2_manifest(key: str, output: Path) -> None:
    output.unlink(missing_ok=True)
    _etag_path(output).unlink(missing_ok=True)
    response = _r2("get-object", key, str(output), missing_ok=True)
    if response is not None:
        load_manifest(output)
        _etag_path(output).write_text(response["ETag"], encoding="utf-8")


def _publish_r2_manifest(key: str, manifest: Path, existing: Path | None) -> None:
    condition = ("--if-none-match", "*") if existing is None else (
        "--if-match", _etag_path(existing).read_text(encoding="utf-8"),
    )
    _r2(
        "put-object", key, "--body", str(manifest), *condition,
        "--content-type", "application/json; charset=utf-8", "--cache-control", "no-cache, max-age=60",
    )


def _write_manifest(manifest: dict, path: Path | None) -> None:
    rendered = json.dumps(manifest, ensure_ascii=False, indent=2) + "\n"
    if path is None:
        print(rendered, end="")
    else:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(rendered.encode("utf-8"))


def _promotion_decision(args: argparse.Namespace) -> str:
    decision = check_promotion_guard(
        args.version_name, load_manifest(args.existing_manifest), allow_rollback=args.allow_rollback,
    )
    if args.git_tags_file is not None and not args.allow_rollback:
        for line in args.git_tags_file.read_text(encoding="utf-8").splitlines():
            tag = line.partition("\t")[2].removeprefix("refs/tags/")
            if is_stable_semver_tag(tag) and compare_semver(args.version_name, tag) < 0:
                return "skip_older"
    return decision


def _build_manifest(args: argparse.Namespace) -> dict:
    raw_notes = args.changelog_md.read_text(encoding="utf-8")
    version = args.version_name.removeprefix("v")
    tag = args.tag or f"v{version}"
    common = {
        "version_name": version,
        "changelog": android.format_user_facing_changelog(android.extract_changelog_section(raw_notes, version)),
        "recent_releases": list(android.iter_user_facing_changelog_entries(raw_notes)),
        "published_at": args.published_at,
    }
    if args.build_windows_manifest:
        return build_windows_manifest(
            **common, installer_path=args.installer, portable_path=args.portable,
            sha256sums_path=args.sha256sums, base_url=args.base_url, github_repo=args.github_repo, tag=tag,
            installer_signature=args.installer_signature,
        )
    return build_docker_manifest(
        **common, image=args.image, stable_tag=tag, digest=args.digest, architectures=args.architectures,
        release_page_url=f"https://github.com/{args.github_repo}/releases/tag/{tag}",
    )


def main(argv: list[str] | None = None) -> int:
    android._safe_reconfigure_stdio()
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--check-stable-tag", metavar="TAG")
    mode.add_argument("--check-promotion", action="store_true")
    mode.add_argument("--check-immutable-sha", action="store_true")
    mode.add_argument("--build-windows-manifest", action="store_true")
    mode.add_argument("--build-docker-manifest", action="store_true")
    mode.add_argument("--fetch-r2-manifest", metavar="KEY")
    mode.add_argument("--publish-r2-manifest", metavar="KEY")
    mode.add_argument("--derive-ed25519-pubkey", action="store_true")
    mode.add_argument("--sign-windows-installer", action="store_true")
    parser.add_argument("--version-name")
    parser.add_argument("--existing-manifest", type=Path)
    parser.add_argument("--git-tags-file", type=Path)
    parser.add_argument("--allow-rollback", action="store_true")
    parser.add_argument("--existing-sha256")
    parser.add_argument("--new-sha256")
    parser.add_argument("--r2-key")
    parser.add_argument("--artifact", type=Path)
    parser.add_argument("--content-type")
    parser.add_argument("--manifest", type=Path)
    parser.add_argument("--tag")
    parser.add_argument("--github-repo")
    parser.add_argument("--changelog-md", type=Path, default=Path("CHANGELOG.md"))
    parser.add_argument("--published-at")
    parser.add_argument("--output", type=Path)
    parser.add_argument("--installer", type=Path)
    parser.add_argument("--installer-signature")
    parser.add_argument("--portable", type=Path)
    parser.add_argument("--sha256sums", type=Path)
    parser.add_argument("--base-url")
    parser.add_argument("--image")
    parser.add_argument("--digest")
    parser.add_argument("--architectures", nargs="+")
    args = parser.parse_args(argv)

    def require(*flags: str) -> None:
        missing = [f"--{flag}" for flag in flags if not getattr(args, flag.replace("-", "_"))]
        if missing:
            parser.error(f"缺少参数：{', '.join(missing)}")

    try:
        if args.check_stable_tag is not None:
            return 0 if is_stable_semver_tag(args.check_stable_tag) else 1
        if args.check_promotion:
            require("version-name")
            print(_promotion_decision(args))
        elif args.check_immutable_sha:
            if args.r2_key is not None:
                require("artifact", "content-type")
                print(store_immutable_r2_asset(args.r2_key, args.artifact, args.content_type))
            else:
                require("new-sha256")
                print(check_immutable_sha256_match(args.existing_sha256, args.new_sha256))
        elif args.fetch_r2_manifest is not None:
            require("output")
            _fetch_r2_manifest(args.fetch_r2_manifest, args.output)
        elif args.publish_r2_manifest is not None:
            require("manifest")
            _publish_r2_manifest(args.publish_r2_manifest, args.manifest, args.existing_manifest)
        elif args.derive_ed25519_pubkey:
            print(derive_ed25519_public_key_b64(os.environ.get("TAURI_SIGNING_PRIVATE_KEY", "")))
        elif args.sign_windows_installer:
            require("version-name", "installer")
            print(
                sign_windows_installer_file(
                    os.environ.get("TAURI_SIGNING_PRIVATE_KEY", ""),
                    args.version_name,
                    args.installer,
                )
            )
        else:
            require("version-name", "github-repo")
            if args.build_windows_manifest:
                require("installer", "portable", "sha256sums")
            else:
                require("image", "digest", "architectures")
            _write_manifest(_build_manifest(args), args.output)
    except (KeyError, OSError, ValueError) as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
