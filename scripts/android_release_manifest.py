"""Android 发布版本号计算与 latest.json 更新清单生成脚本（纯 Python 标准库）。"""

from __future__ import annotations

import argparse
from collections.abc import Iterator
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import sys
from urllib.parse import urlsplit

SCHEMA_VERSION = 1
PLATFORM_ANDROID = "android"
MAX_MAJOR = 200_000
MAX_MINOR = 99
MAX_PATCH = 99
MAX_ANDROID_VERSION_CODE = 2_100_000_000
HASH_CHUNK_SIZE = 1024 * 1024
DEFAULT_MAX_RECENT_RELEASES = 8
MAX_RECENT_RELEASES_LIMIT = 12

SEMVER_WITH_OPTIONAL_V_RE = re.compile(
    r"\Av?(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)"
    r"(?:-((?:0|[1-9]\d*|\d*[A-Za-z-][0-9A-Za-z-]*)"
    r"(?:\.(?:0|[1-9]\d*|\d*[A-Za-z-][0-9A-Za-z-]*))*))?\Z"
)

UTC_ISO8601_RE = re.compile(r"\A\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z\Z")
DATE_YYYY_MM_DD_RE = re.compile(r"\A\d{4}-\d{2}-\d{2}\Z")


def _parse_semver_components(version: str) -> tuple[str, int, int, int]:
    """解析带可选前导 v 的严格 SemVer，返回 (无前导v版本号, major, minor, patch)。"""
    if not isinstance(version, str):
        raise ValueError(f"版本号必须为字符串，实际为：{type(version).__name__}")
    match = SEMVER_WITH_OPTIONAL_V_RE.fullmatch(version)
    if match is None:
        raise ValueError(
            f"非法 SemVer 版本号：{version!r}（仅允许 X.Y.Z 或 X.Y.Z-prerelease，可选前导小写 v，禁止空白与 +build 元数据）"
        )
    normalized = version[1:] if version.startswith("v") else version
    return normalized, int(match.group(1)), int(match.group(2)), int(match.group(3))


def compute_version_code(version: str) -> int:
    """按 major * 10000 + minor * 100 + patch 计算确定性 Android versionCode。"""
    _, major, minor, patch = _parse_semver_components(version)
    if not (0 <= major <= MAX_MAJOR):
        raise ValueError(
            f"major 版本号越界：{major}（允许范围 0..{MAX_MAJOR}，原始输入：{version!r}）"
        )
    if not (0 <= minor <= MAX_MINOR):
        raise ValueError(
            f"minor 版本号越界：{minor}（允许范围 0..{MAX_MINOR}，原始输入：{version!r}）"
        )
    if not (0 <= patch <= MAX_PATCH):
        raise ValueError(
            f"patch 版本号越界：{patch}（允许范围 0..{MAX_PATCH}，原始输入：{version!r}）"
        )
    code = major * 10_000 + minor * 100 + patch
    if code <= 0:
        raise ValueError(f"计算得到的 versionCode 必须大于 0，原始输入：{version!r}")
    return code


def _validate_int_field(value: object, *, field_name: str) -> int:
    if isinstance(value, bool) or not isinstance(value, int):
        raise ValueError(f"{field_name} 必须为整数，实际为：{value!r}")
    return value


def _contains_forbidden_url_chars(value: str) -> bool:
    return any(ch.isspace() or ord(ch) < 32 or ord(ch) == 127 for ch in value)


def validate_https_url(
    url: str,
    *,
    field_name: str = "downloadUrl",
    allow_query_or_fragment: bool = True,
) -> str:
    """校验 URL 必须为合法 https:// 地址且不含任何空白或控制字符。"""
    if not isinstance(url, str) or not url:
        raise ValueError(f"{field_name} 不能为空")
    if _contains_forbidden_url_chars(url):
        raise ValueError(f"{field_name} 不能包含空白、换行或控制字符：{url!r}")
    if not url.startswith("https://"):
        raise ValueError(f"{field_name} 必须以 https:// 开头：{url!r}")

    parsed = urlsplit(url)
    if parsed.scheme != "https" or not parsed.netloc or not parsed.hostname:
        raise ValueError(f"{field_name} 缺少有效主机名：{url!r}")
    if parsed.username is not None or parsed.password is not None:
        raise ValueError(f"{field_name} 不允许包含内嵌凭据：{url!r}")
    try:
        _ = parsed.port
    except ValueError as exc:
        raise ValueError(f"{field_name} 端口号非法：{url!r}") from exc
    if not allow_query_or_fragment and (parsed.query or parsed.fragment):
        raise ValueError(f"{field_name} 不允许包含查询参数或锚点：{url!r}")
    return url


def validate_object_key(object_key: str) -> str:
    """校验对象存储相对路径键，拒绝空白、反斜杠、协议前缀与路径穿越。"""
    if not isinstance(object_key, str) or not object_key:
        raise ValueError("apk_object_key 不能为空")
    if _contains_forbidden_url_chars(object_key):
        raise ValueError(f"apk_object_key 不能包含空白、换行或控制字符：{object_key!r}")
    if "\\" in object_key or "://" in object_key or "?" in object_key or "#" in object_key:
        raise ValueError(f"apk_object_key 包含非法字符：{object_key!r}")

    normalized = object_key.lstrip("/")
    if not normalized or normalized.endswith("/"):
        raise ValueError(f"apk_object_key 必须指向具体文件路径：{object_key!r}")
    segments = normalized.split("/")
    if any(seg in ("", ".", "..") for seg in segments):
        raise ValueError(f"apk_object_key 包含非法路径段：{object_key!r}")
    return normalized


def build_download_url(
    *,
    base_url: str | None = None,
    apk_object_key: str | None = None,
    download_url: str | None = None,
) -> str:
    """根据显式 download_url 或 (base_url + apk_object_key) 拼装并校验 HTTPS 下载链接。"""
    if download_url is not None:
        if base_url is not None or apk_object_key is not None:
            raise ValueError("不能同时指定 download_url 与 base_url/apk_object_key")
        return validate_https_url(download_url, field_name="downloadUrl")

    if base_url is None or apk_object_key is None:
        raise ValueError("必须同时提供 base_url 与 apk_object_key（或直接提供 download_url）")

    validated_base = validate_https_url(
        base_url,
        field_name="baseUrl",
        allow_query_or_fragment=False,
    )
    normalized_key = validate_object_key(apk_object_key)
    joined = f"{validated_base.rstrip('/')}/{normalized_key}"
    return validate_https_url(joined, field_name="downloadUrl")


def compute_file_sha256_and_size(apk_path: Path | str) -> tuple[str, int]:
    """流式读取 APK 文件，返回 (64位小写 SHA-256, 精确字节数)。"""
    path = Path(apk_path)
    if not path.exists():
        raise FileNotFoundError(f"找不到 APK 文件：{path}")
    if not path.is_file():
        raise ValueError(f"APK 路径不是常规文件：{path}")

    hasher = hashlib.sha256()
    total_size = 0
    with path.open("rb") as fp:
        while True:
            chunk = fp.read(HASH_CHUNK_SIZE)
            if not chunk:
                break
            hasher.update(chunk)
            total_size += len(chunk)

    if total_size <= 0:
        raise ValueError(f"APK 文件为空（0 字节）：{path}")
    return hasher.hexdigest().lower(), total_size


def _validate_published_at(published_at: str | None) -> str:
    if published_at is None:
        return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    if not isinstance(published_at, str) or not UTC_ISO8601_RE.fullmatch(published_at):
        raise ValueError(
            f"publishedAt 格式非法：{published_at!r}（需为 YYYY-MM-DDTHH:MM:SSZ UTC 时间戳）"
        )
    try:
        datetime.strptime(published_at, "%Y-%m-%dT%H:%M:%SZ")
    except ValueError as exc:
        raise ValueError(f"publishedAt 日期时间无效：{published_at!r}") from exc
    return published_at


def _validate_recent_published_at(published_at: object) -> str:
    if published_at is None or published_at == "":
        return ""
    if not isinstance(published_at, str):
        raise ValueError(f"recentReleases.publishedAt 必须为字符串，实际为：{type(published_at).__name__}")
    trimmed = published_at.strip()
    if not trimmed:
        return ""
    if DATE_YYYY_MM_DD_RE.fullmatch(trimmed):
        try:
            datetime.strptime(trimmed, "%Y-%m-%d")
        except ValueError as exc:
            raise ValueError(f"recentReleases.publishedAt 日期无效：{trimmed!r}") from exc
        return trimmed
    return _validate_published_at(trimmed)


def normalize_recent_release(item: object) -> dict[str, str]:
    if not isinstance(item, dict):
        raise ValueError("recentReleases 每项必须为对象")
    version, _, _, _ = _parse_semver_components(item.get("versionName"))
    published_at = _validate_recent_published_at(item.get("publishedAt", ""))
    changelog = item.get("changelog")
    if not isinstance(changelog, str):
        raise ValueError("recentReleases.changelog 必须为字符串")
    return {
        "versionName": version,
        "publishedAt": published_at,
        "changelog": changelog.replace("\r\n", "\n").replace("\r", "\n").strip(),
    }


def _validate_recent_releases(recent_releases: object) -> list[dict[str, object]]:
    if not isinstance(recent_releases, list):
        raise ValueError(f"recentReleases 必须为列表，实际为：{type(recent_releases).__name__}")

    deduped: list[dict[str, object]] = []
    seen_codes: set[int] = set()
    for idx, item in enumerate(recent_releases):
        entry = normalize_recent_release(item)
        raw_code = item.get("versionCode")
        if raw_code is None:
            resolved_code = compute_version_code(entry["versionName"])
        else:
            resolved_code = _validate_int_field(raw_code, field_name=f"recentReleases[{idx}].versionCode")
            if not (0 < resolved_code <= MAX_ANDROID_VERSION_CODE):
                raise ValueError(
                    f"recentReleases[{idx}].versionCode 越界：{resolved_code}（允许范围 1..{MAX_ANDROID_VERSION_CODE}）"
                )

        if not entry["changelog"] or resolved_code in seen_codes:
            continue
        seen_codes.add(resolved_code)
        deduped.append({**entry, "versionCode": resolved_code})

    deduped.sort(key=lambda entry: int(entry["versionCode"]), reverse=True)
    return deduped[:MAX_RECENT_RELEASES_LIMIT]


def build_android_latest_manifest(
    *,
    apk_path: Path | str,
    version_name: str,
    version_code: int | None = None,
    base_url: str | None = None,
    apk_object_key: str | None = None,
    sha256sums_object_key: str | None = None,
    download_url: str | None = None,
    release_page_url: str = "",
    changelog: str = "",
    min_version_code: int = 0,
    published_at: str | None = None,
    recent_releases: list[dict[str, object]] | None = None,
    existing_manifest: dict | None = None,
    allow_lower_min_version: bool = False,
) -> dict[str, object]:
    """基于真实 APK 文件构建符合 Android 客户端契约的 latest.json 清单对象。"""
    if __package__:
        from .release_manifest import resolve_effective_min_version_code
    else:
        from release_manifest import resolve_effective_min_version_code

    normalized_version_name, _, _, _ = _parse_semver_components(version_name)

    if version_code is None:
        resolved_version_code = compute_version_code(normalized_version_name)
    else:
        resolved_version_code = _validate_int_field(version_code, field_name="versionCode")
        if not (0 < resolved_version_code <= MAX_ANDROID_VERSION_CODE):
            raise ValueError(
                f"versionCode 越界：{resolved_version_code}（允许范围 1..{MAX_ANDROID_VERSION_CODE}）"
            )

    resolved_min_version_code = resolve_effective_min_version_code(
        normalized_version_name,
        min_version_code,
        existing_manifest,
        allow_lower=allow_lower_min_version,
        version_code=resolved_version_code,
    )

    resolved_published_at = _validate_published_at(published_at)
    sha256_hex, file_size = compute_file_sha256_and_size(apk_path)
    resolved_download_url = build_download_url(
        base_url=base_url,
        apk_object_key=apk_object_key,
        download_url=download_url,
    )

    if not isinstance(release_page_url, str):
        raise ValueError(f"releasePageUrl 必须为字符串，实际为：{type(release_page_url).__name__}")
    resolved_release_page_url = (
        validate_https_url(release_page_url, field_name="releasePageUrl")
        if release_page_url != ""
        else ""
    )

    if not isinstance(changelog, str):
        raise ValueError(f"changelog 必须为字符串，实际为：{type(changelog).__name__}")
    normalized_changelog = changelog.replace("\r\n", "\n").replace("\r", "\n").strip()

    manifest: dict[str, object] = {
        "schemaVersion": SCHEMA_VERSION,
        "platform": PLATFORM_ANDROID,
        "versionName": normalized_version_name,
        "versionCode": resolved_version_code,
        "minVersionCode": resolved_min_version_code,
        "publishedAt": resolved_published_at,
        "fileSize": file_size,
        "sha256": sha256_hex,
        "downloadUrl": resolved_download_url,
        "releasePageUrl": resolved_release_page_url,
        "changelog": normalized_changelog,
    }
    if sha256sums_object_key is not None:
        if base_url is None:
            raise ValueError("指定 --sha256sums-object-key 时必须同时提供 --base-url")
        manifest["sha256sumsUrl"] = build_download_url(
            base_url=base_url,
            apk_object_key=sha256sums_object_key,
        )
    if recent_releases is not None:
        validated_recent = _validate_recent_releases(recent_releases)
        if validated_recent:
            manifest["recentReleases"] = validated_recent
    return manifest


_HTML_COMMENT_RE = re.compile(r"<!--.*?-->", re.DOTALL)
_MD_LINK_RE = re.compile(r"\[([^\]]+)\]\((https?://[^)]+)\)")
_MD_BOLD_RE = re.compile(r"\*\*([^*]+)\*\*|__([^_]+)__")
_MD_CODE_RE = re.compile(r"`([^`]+)`")
_PR_META_SUFFIX_RE = re.compile(
    r"\s+(?:by\s+@[\w\-\[\]]+\s+in\s+https?://\S+|\(#\d+\))\s*$",
    re.IGNORECASE,
)
_NOISE_PATTERNS = (
    "dependabot[bot]",
    "chore(ci):",
    "chore(deps):",
    "chore(deps-dev):",
    "bump actions/",
    "bump gradle/",
)


def extract_changelog_section(changelog_md: str, version: str) -> str:
    """从 CHANGELOG.md 中精确提取目标版本段落（不含顶层版本标题行）。"""
    normalized_version, _, _, _ = _parse_semver_components(version)
    lines = changelog_md.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    heading_re = re.compile(
        rf"^\s*##\s+\[?v?{re.escape(normalized_version)}\]?(?:\s+-\s+.*|\s*)$",
        re.IGNORECASE,
    )
    next_h2_re = re.compile(r"^\s*##\s+")

    start_idx: int | None = None
    for idx, line in enumerate(lines):
        if heading_re.match(line):
            start_idx = idx + 1
            break
    if start_idx is None:
        return ""

    end_idx = len(lines)
    for idx in range(start_idx, len(lines)):
        if next_h2_re.match(lines[idx]):
            end_idx = idx
            break

    return "\n".join(lines[start_idx:end_idx]).strip()


_RECENT_HEADING_RE = re.compile(
    r"^\s*##\s+\[?([^\]\s]+)\]?(?:\s+-\s+(\d{4}-\d{2}-\d{2})(?:\s+.*)?|\s*)$"
)


def _parse_version_h2_header(line: str) -> tuple[bool, str | None, str]:
    """识别版本段落分界，返回归一化版本名和发布日期。"""
    match = _RECENT_HEADING_RE.match(line)
    if match is None:
        return False, None, ""
    raw_token = match.group(1)
    if raw_token.lower() == "unreleased":
        return True, None, ""
    raw_date = match.group(2) or ""
    try:
        normalized_version, _, _, _ = _parse_semver_components(raw_token)
    except ValueError:
        return False, None, ""

    published_at = ""
    if raw_date and DATE_YYYY_MM_DD_RE.fullmatch(raw_date):
        try:
            datetime.strptime(raw_date, "%Y-%m-%d")
            published_at = raw_date
        except ValueError:
            published_at = ""
    return True, normalized_version, published_at


def iter_user_facing_changelog_entries(changelog_md: str) -> Iterator[dict[str, str]]:
    """遍历 CHANGELOG 中带用户向说明的 SemVer 版本段落。"""
    lines = changelog_md.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    boundaries = []
    for idx, line in enumerate(lines):
        is_boundary, version, published_at = _parse_version_h2_header(line)
        if is_boundary:
            boundaries.append((idx, version, published_at))
    for pos, (start, version, published_at) in enumerate(boundaries):
        if version is None:
            continue
        end = boundaries[pos + 1][0] if pos + 1 < len(boundaries) else len(lines)
        changelog = format_user_facing_changelog("\n".join(lines[start + 1 : end]).strip())
        if changelog:
            yield {"versionName": version, "publishedAt": published_at, "changelog": changelog}


def extract_recent_changelog_entries(
    changelog_md: str,
    *,
    up_to_version: str | None = None,
    max_entries: int = DEFAULT_MAX_RECENT_RELEASES,
) -> list[dict[str, object]]:
    """从 CHANGELOG.md 中按版本倒序提取最近若干个已清洗的用户向版本更新日志。"""
    if isinstance(max_entries, bool) or not isinstance(max_entries, int) or not (1 <= max_entries <= MAX_RECENT_RELEASES_LIMIT):
        raise ValueError(f"max_entries 必须为 1..{MAX_RECENT_RELEASES_LIMIT} 的整数，实际为：{max_entries!r}")

    max_code: int | None = None
    if up_to_version is not None:
        max_code = compute_version_code(up_to_version)

    entries: list[dict[str, object]] = []
    seen_codes: set[int] = set()
    for entry in iter_user_facing_changelog_entries(changelog_md):
        try:
            version_code = compute_version_code(entry["versionName"])
        except ValueError:
            continue
        if max_code is not None and version_code > max_code:
            continue
        if version_code in seen_codes:
            continue
        seen_codes.add(version_code)
        entries.append({**entry, "versionCode": version_code})

    entries.sort(key=lambda item: int(item["versionCode"]), reverse=True)
    return entries[:max_entries]


def _clean_inline_markdown(text: str) -> str:
    cleaned = _MD_LINK_RE.sub(r"\1", text)
    cleaned = _MD_BOLD_RE.sub(lambda m: m.group(1) or m.group(2) or "", cleaned)
    cleaned = _MD_CODE_RE.sub(r"\1", cleaned)
    cleaned = _PR_META_SUFFIX_RE.sub("", cleaned)
    cleaned = re.sub(r"\s{2,}", " ", cleaned)
    return cleaned.strip()


def _map_section_heading(raw_heading: str) -> str | None:
    title = _clean_inline_markdown(re.sub(r"^#{1,6}\s*", "", raw_heading)).strip("【】 ")
    lower = title.lower()
    if not title:
        return None
    if lower in ("what's changed", "whats changed", "changes"):
        return None
    if any(k in title for k in ("新增", "新特性")) or any(k in lower for k in ("added", "feature")):
        return "【新增功能】"
    if any(k in title for k in ("修复", "优化", "改进")) or any(k in lower for k in ("fixed", "fix", "improved", "improvement")):
        return "【修复与优化】"
    if any(k in title for k in ("变更", "注意")) or "breaking" in lower:
        return "【重要变更】"
    return f"【{title}】"


def _is_noise_line(line_lower: str) -> bool:
    if line_lower.startswith("**full changelog**") or line_lower.startswith("full changelog:"):
        return True
    return any(pat in line_lower for pat in _NOISE_PATTERNS)


def format_user_facing_changelog(raw_text: str) -> str:
    """将 Markdown / GitHub 自动日志清洗为面向上线弹窗的简洁中文纯文本。"""
    without_comments = _HTML_COMMENT_RE.sub("", raw_text.replace("\r\n", "\n").replace("\r", "\n"))
    sections: list[tuple[str | None, list[str]]] = []
    current_heading: str | None = None
    current_items: list[str] = []
    skip_contributors_section = False

    def flush_section() -> None:
        nonlocal current_heading, current_items
        if current_items:
            sections.append((current_heading, list(current_items)))
        current_heading = None
        current_items = []

    for raw_line in without_comments.split("\n"):
        stripped = raw_line.strip()
        if not stripped:
            continue
        lower = stripped.lower()

        if re.match(r"^#{1,6}\s+", stripped):
            heading_body = re.sub(r"^#{1,6}\s*", "", stripped).strip().lower()
            if "new contributors" in heading_body:
                flush_section()
                skip_contributors_section = True
                continue
            skip_contributors_section = False
            mapped = _map_section_heading(stripped)
            if mapped is not None:
                flush_section()
                current_heading = mapped
            continue

        if skip_contributors_section or _is_noise_line(lower):
            continue

        if stripped.startswith("【") and stripped.endswith("】") and len(stripped) <= 24:
            flush_section()
            current_heading = stripped
            continue

        leading_spaces = len(raw_line) - len(raw_line.lstrip(" "))
        sub_bullet_match = re.match(r"^(?:[-*+]|·)\s+(.*)$", stripped)
        primary_bullet_match = re.match(r"^(?:[-*+]|•)\s+(.*)$", stripped)

        if sub_bullet_match and (leading_spaces >= 2 or stripped.startswith("· ")):
            cleaned = _clean_inline_markdown(sub_bullet_match.group(1))
            if cleaned and not _is_noise_line(cleaned.lower()):
                current_items.append(f"  · {cleaned}")
        elif primary_bullet_match:
            cleaned = _clean_inline_markdown(primary_bullet_match.group(1))
            if cleaned and not _is_noise_line(cleaned.lower()):
                current_items.append(f"• {cleaned}")
        else:
            cleaned = _clean_inline_markdown(stripped)
            if cleaned and not _is_noise_line(cleaned.lower()):
                current_items.append(f"• {cleaned}")

    flush_section()
    if not sections:
        return ""

    blocks: list[str] = []
    for heading, items in sections:
        if heading:
            blocks.append("\n".join([heading, *items]))
        else:
            blocks.append("\n".join(items))
    return "\n\n".join(blocks).strip()


def _safe_reconfigure_stdio() -> None:
    for stream in (sys.stdout, sys.stderr):
        reconfigure = getattr(stream, "reconfigure", None)
        if callable(reconfigure):
            try:
                reconfigure(encoding="utf-8", errors="replace")
            except OSError:
                pass


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="计算 Android 确定性 versionCode 并生成 latest.json 更新清单。"
    )
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument(
        "--compute-version-code",
        metavar="VERSION",
        dest="compute_version_code_ver",
        help="根据严格 SemVer 计算确定性 versionCode 并直接输出整数",
    )
    mode.add_argument(
        "--build-manifest",
        action="store_true",
        help="读取 APK 文件并生成 latest.json 更新清单",
    )
    mode.add_argument(
        "--extract-changelog",
        type=Path,
        metavar="CHANGELOG_MD",
        dest="extract_changelog_path",
        help="从 CHANGELOG.md 中提取指定 --version-name 的更新说明",
    )
    mode.add_argument(
        "--format-changelog-file",
        type=Path,
        metavar="RAW_FILE",
        dest="format_changelog_path",
        help="将原始 Markdown / GitHub 自动日志清洗为面向用户的纯文本更新说明",
    )

    parser.add_argument("--apk", type=Path, help="已签名的 APK 文件路径")
    parser.add_argument("--version-name", help="发布版本号（如 0.6.1）")
    parser.add_argument(
        "--version-code",
        type=int,
        default=None,
        help="整数 versionCode（未提供时按 --version-name 自动计算）",
    )
    parser.add_argument("--base-url", default=None, help="HTTPS 分发基础地址（如 https://dl.20190415.cloud）")
    parser.add_argument(
        "--apk-object-key",
        default=None,
        help="APK 相对对象键（如 android/releases/FlameContractor-0.6.1-android-universal-release.apk）",
    )
    parser.add_argument(
        "--sha256sums-object-key",
        default=None,
        help="可选 SHA256SUMS 相对对象键（如 android/releases/SHA256SUMS-android-0.6.1.txt）",
    )
    parser.add_argument(
        "--download-url",
        default=None,
        help="可选直填 HTTPS APK 下载链接（与 --base-url/--apk-object-key 互斥）",
    )
    parser.add_argument("--release-page-url", default="", help="可选 HTTPS GitHub Release 页面地址")
    parser.add_argument("--changelog", default=None, help="内联更新说明文本")
    parser.add_argument("--changelog-file", type=Path, default=None, help="UTF-8 更新说明文件路径")
    parser.add_argument(
        "--changelog-md",
        type=Path,
        default=None,
        help="可选 CHANGELOG.md 路径，在 --build-manifest 时自动提取最近版本日志写入 recentReleases",
    )
    parser.add_argument(
        "--max-recent-releases",
        type=int,
        default=DEFAULT_MAX_RECENT_RELEASES,
        help=f"随 --changelog-md 写入 recentReleases 的最大版本数量（默认 {DEFAULT_MAX_RECENT_RELEASES}，上限 {MAX_RECENT_RELEASES_LIMIT}）",
    )
    parser.add_argument(
        "--user-facing",
        action="store_true",
        help="仅与 --extract-changelog 同用：输出面向弹窗展示的清洗后纯文本",
    )
    parser.add_argument("--min-version-code", type=int, default=0, help="强制更新最低版本码（默认 0）")
    parser.add_argument("--existing-manifest", type=Path, help="保留同版本现行清单中较高的最低版本码")
    parser.add_argument("--allow-lower-min-version", action="store_true", help="允许下调同版本最低版本码")
    parser.add_argument(
        "--published-at",
        default=None,
        help="可选发布时间（YYYY-MM-DDTHH:MM:SSZ，默认取当前 UTC 时间）",
    )
    parser.add_argument("--output", type=Path, default=None, help="输出文件路径（省略则打印到 stdout）")
    return parser


def main(argv: list[str] | None = None) -> int:
    _safe_reconfigure_stdio()
    parser = _build_parser()
    args = parser.parse_args(argv)

    try:
        if args.compute_version_code_ver is not None:
            print(compute_version_code(args.compute_version_code_ver))
            return 0

        if args.extract_changelog_path is not None:
            if args.version_name is None:
                raise ValueError("--extract-changelog 模式必须提供 --version-name")
            if not args.extract_changelog_path.is_file():
                raise FileNotFoundError(f"找不到 CHANGELOG 文件：{args.extract_changelog_path}")
            md_text = args.extract_changelog_path.read_bytes().decode("utf-8")
            section_text = extract_changelog_section(md_text, args.version_name)
            result_text = (
                format_user_facing_changelog(section_text) if args.user_facing else section_text
            )
            payload = (result_text + "\n") if result_text else ""
            if args.output is not None:
                args.output.parent.mkdir(parents=True, exist_ok=True)
                args.output.write_bytes(payload.encode("utf-8"))
            else:
                sys.stdout.write(payload)
            return 0

        if args.format_changelog_path is not None:
            if not args.format_changelog_path.is_file():
                raise FileNotFoundError(f"找不到原始更新说明文件：{args.format_changelog_path}")
            raw_text = args.format_changelog_path.read_bytes().decode("utf-8")
            cleaned = format_user_facing_changelog(raw_text)
            payload = (cleaned + "\n") if cleaned else ""
            if args.output is not None:
                args.output.parent.mkdir(parents=True, exist_ok=True)
                args.output.write_bytes(payload.encode("utf-8"))
            else:
                sys.stdout.write(payload)
            return 0

        if args.apk is None:
            raise ValueError("--build-manifest 模式必须提供 --apk")
        if args.version_name is None:
            raise ValueError("--build-manifest 模式必须提供 --version-name")
        if args.changelog is not None and args.changelog_file is not None:
            raise ValueError("不能同时指定 --changelog 与 --changelog-file")

        if args.changelog_file is not None:
            if not args.changelog_file.is_file():
                raise FileNotFoundError(f"找不到更新说明文件：{args.changelog_file}")
            changelog_text = args.changelog_file.read_bytes().decode("utf-8")
        else:
            changelog_text = args.changelog if args.changelog is not None else ""

        recent_releases: list[dict[str, object]] | None = None
        if args.changelog_md is not None:
            if not args.changelog_md.is_file():
                raise FileNotFoundError(f"找不到 CHANGELOG 文件：{args.changelog_md}")
            full_changelog_md = args.changelog_md.read_bytes().decode("utf-8")
            recent_releases = extract_recent_changelog_entries(
                full_changelog_md,
                up_to_version=args.version_name,
                max_entries=args.max_recent_releases,
            )

        existing_manifest = None
        if args.existing_manifest is not None:
            existing_manifest = json.loads(args.existing_manifest.read_bytes())
            if not isinstance(existing_manifest, dict):
                raise ValueError("--existing-manifest 必须包含 JSON 对象")

        manifest = build_android_latest_manifest(
            apk_path=args.apk,
            version_name=args.version_name,
            version_code=args.version_code,
            base_url=args.base_url,
            apk_object_key=args.apk_object_key,
            sha256sums_object_key=args.sha256sums_object_key,
            download_url=args.download_url,
            release_page_url=args.release_page_url,
            changelog=changelog_text,
            min_version_code=args.min_version_code,
            published_at=args.published_at,
            recent_releases=recent_releases,
            existing_manifest=existing_manifest,
            allow_lower_min_version=args.allow_lower_min_version,
        )

        rendered = json.dumps(manifest, ensure_ascii=False, indent=2) + "\n"
        if args.output is not None:
            args.output.parent.mkdir(parents=True, exist_ok=True)
            args.output.write_bytes(rendered.encode("utf-8"))
            print(
                f"MANIFEST_OK: {args.output} "
                f"(versionName={manifest['versionName']}, "
                f"versionCode={manifest['versionCode']}, "
                f"fileSize={manifest['fileSize']}, "
                f"sha256={manifest['sha256']})"
            )
        else:
            sys.stdout.write(rendered)
    except (FileNotFoundError, ValueError, OSError, UnicodeDecodeError) as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
