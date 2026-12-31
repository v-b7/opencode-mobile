#!/usr/bin/env python3
"""Builds a signed release APK locally, tags it, pushes, and publishes a GitHub Release.

Usage:
  python scripts/publish-release.py [--notes TEXT | --notes-file FILE] [--dry-run]

The version is X.Y.Z.N: X.Y.Z comes from the latest official android/vX.Y.Z tag reachable from
HEAD, N is this fork's release count for that version (the next one is picked from the existing
vX.Y.Z.* tags). The script writes it to android/VERSION, commits that, builds :app:assembleRelease
(signed with the shared release key from ~/.config/opencode/android-release-keystore.properties),
checks the APK's signer certificate, and attaches opencode-android-<version>.apk plus
SHA256SUMS.txt to a GitHub Release. GitHub API auth comes from GITHUB_TOKEN/GH_TOKEN or, failing
that, the credential Git Credential Manager keeps for github.com; the token is never printed.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import NoReturn

ANDROID = Path(__file__).resolve().parent.parent
ROOT = ANDROID.parent
VERSION_FILE = ANDROID / "VERSION"
APK = ANDROID / "app/build/outputs/apk/release/app-release.apk"
ASSET_PREFIX = "opencode-android"
# android-release.keystore (alias release): must match the installed fork app's signer.
EXPECTED_CERT_SHA256 = "ebc09dc3cbe914e8de49018ad4a536626ff4f65d32c2395676f27f8dfc583b89"


def die(message: str) -> NoReturn:
    print(f"publish-release: {message}", file=sys.stderr)
    sys.exit(1)


def run(args: list[str], *, cwd: Path = ROOT, env: dict[str, str] | None = None, check: bool = True) -> subprocess.CompletedProcess:
    result = subprocess.run(args, cwd=cwd, env=env, text=True, capture_output=True)
    if check and result.returncode != 0:
        die(f"{' '.join(args)} failed ({result.returncode}):\n{result.stdout}{result.stderr}")
    return result


def git(*args: str, check: bool = True) -> str:
    return run(["git", *args], check=check).stdout.strip()


def current_version() -> tuple[str, str]:
    """Returns (base X.Y.Z from the official tag, next fork version X.Y.Z.N)."""
    base = git("describe", "--tags", "--match", "android/v*", "--abbrev=0").removeprefix("android/v")
    if not re.fullmatch(r"\d+\.\d+\.\d+", base):
        die(f"Unexpected official tag for the base version: android/v{base}")
    counters = []
    for tag in git("tag", "-l", f"v{base}.*").splitlines():
        match = re.fullmatch(rf"v{re.escape(base)}\.(\d+)", tag.strip())
        if match:
            counters.append(int(match.group(1)))
    nxt = max(counters, default=0) + 1
    return base, f"{base}.{nxt}"


def tool_env() -> dict[str, str]:
    """The environment Gradle and apksigner need on this machine."""
    env = dict(os.environ)
    java = "java.exe" if os.name == "nt" else "java"
    if not (env.get("JAVA_HOME") and (Path(env["JAVA_HOME"]) / "bin" / java).exists()):
        for candidate in (
            Path(r"C:\Program Files\Android\Android Studio\jbr"),
            Path.home() / ".gradle/jdks/eclipse_adoptium-21-amd64-windows.2",
        ):
            if (candidate / "bin" / java).exists():
                env["JAVA_HOME"] = str(candidate)
                break
    if not env.get("ANDROID_HOME") and not env.get("ANDROID_SDK_ROOT"):
        sdk = Path(env.get("LOCALAPPDATA", "")) / "Android/Sdk"
        if sdk.exists():
            env["ANDROID_HOME"] = str(sdk)
    return env


def android_sdk() -> Path:
    env = os.environ
    return Path(env.get("ANDROID_HOME") or env.get("ANDROID_SDK_ROOT") or (Path(env.get("LOCALAPPDATA", "")) / "Android/Sdk"))


def build(version: str) -> Path:
    env = tool_env()
    env["OC_VERSION_NAME"] = version
    gradlew = ANDROID / ("gradlew.bat" if os.name == "nt" else "gradlew")
    result = run([str(gradlew), ":app:assembleRelease", "--console=plain"], cwd=ANDROID, env=env, check=False)
    if result.returncode != 0:
        print(result.stdout)
        print(result.stderr, file=sys.stderr)
        die(f"gradle build failed ({result.returncode})")
    if not APK.exists():
        die(f"Gradle succeeded but {APK} is missing")
    return APK


def find_apksigner() -> Path:
    build_tools = android_sdk() / "build-tools"
    candidates = sorted(build_tools.glob("*/apksigner*")) if build_tools.exists() else []
    for candidate in reversed(candidates):
        if candidate.is_file():
            return candidate
    die(f"apksigner not found under {build_tools}")
    raise AssertionError("unreachable")


def verify_signature(apk: Path) -> None:
    result = run([str(find_apksigner()), "verify", "--print-certs", str(apk)], env=tool_env(), check=False)
    output = result.stdout + result.stderr
    if result.returncode != 0:
        die(f"apksigner rejected {apk}:\n{output}")
    match = re.search(r"Signer #1 certificate SHA-256 digest: ([0-9a-fA-F:]+)", output)
    if not match:
        die(f"Could not read the signer certificate of {apk}")
    digest = match.group(1).replace(":", "").lower()
    if digest != EXPECTED_CERT_SHA256:
        die(f"{apk} is signed with {digest}, not the shared release key {EXPECTED_CERT_SHA256}")
    print(f"Signer: {digest} (shared release key)")


def git_credential_password(host: str = "github.com") -> str | None:
    try:
        result = subprocess.run(
            ["git", "credential", "fill"],
            cwd=ROOT, input=f"protocol=https\nhost={host}\n\n", text=True, capture_output=True, timeout=60,
        )
    except (OSError, subprocess.TimeoutExpired):
        return None
    if result.returncode != 0:
        return None
    for line in result.stdout.splitlines():
        if line.startswith("password="):
            return line.removeprefix("password=").strip() or None
    return None


def github_token() -> str:
    token = os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN") or git_credential_password()
    if not token:
        die("No GitHub token: set GITHUB_TOKEN, or sign in for github.com with Git Credential Manager")
    return token


def github_repo() -> str:
    url = git("remote", "get-url", "origin")
    match = re.search(r"github\.com[:/]([^/]+)/([^/]+?)(?:\.git)?$", url)
    if not match:
        die(f"origin is not a GitHub repository: {url}")
    return f"{match.group(1)}/{match.group(2)}"


def headers_for(token: str) -> dict[str, str]:
    return {
        "Authorization": f"Bearer {token}",
        "Accept": "application/vnd.github+json",
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": "opencode-fork-release",
        "Content-Type": "application/json",
    }


def release_exists(repo: str, tag: str, token: str) -> bool:
    request = urllib.request.Request(f"https://api.github.com/repos/{repo}/releases/tags/{tag}", headers=headers_for(token), method="GET")
    try:
        with urllib.request.urlopen(request, timeout=60):
            return True
    except urllib.error.HTTPError as error:
        if error.code == 404:
            return False
        die(f"GitHub API GET releases/tags/{tag} -> HTTP {error.code}: {error.read().decode('utf-8', errors='replace')}")
        raise AssertionError("unreachable")


def api(method: str, url: str, token: str, payload: dict | None = None, data: bytes | None = None, content_type: str | None = None) -> dict:
    headers = {
        "Authorization": f"Bearer {token}",
        "Accept": "application/vnd.github+json",
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": "opencode-fork-release",
    }
    body = None
    if payload is not None:
        body = json.dumps(payload).encode("utf-8")
        headers["Content-Type"] = "application/json"
    elif data is not None:
        body = data
        headers["Content-Type"] = content_type or "application/octet-stream"
    request = urllib.request.Request(url, data=body, headers=headers, method=method)
    try:
        with urllib.request.urlopen(request, timeout=600) as response:
            text = response.read().decode("utf-8")
    except urllib.error.HTTPError as error:
        detail = error.read().decode("utf-8", errors="replace")
        die(f"GitHub API {method} {url} -> HTTP {error.code}: {detail}")
        raise AssertionError("unreachable")
    return json.loads(text) if text else {}


def release_notes(version: str, base: str) -> str:
    fork_tags = [tag for tag in git("tag", "-l", "v*").splitlines() if re.fullmatch(r"v\d+\.\d+\.\d+\.\d+", tag.strip())]
    def key(tag: str) -> tuple[int, ...]:
        return tuple(int(part) for part in tag.strip().removeprefix("v").split("."))

    older = [tag for tag in fork_tags if key(tag) < key(f"v{version}")]
    previous = max(older, key=key) if older else f"android/v{base}"
    log = git("log", "--pretty=format:- %s (%h)", f"{previous}..HEAD")
    lines = [line for line in log.splitlines() if line.strip()][:200]
    return "\n".join(lines) if lines else f"OpenCode {version}"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--notes", help="release notes text (default: commits since the previous release)")
    parser.add_argument("--notes-file", type=Path, help="read release notes from a file")
    parser.add_argument("--dry-run", action="store_true", help="print the next version and exit without changing anything")
    args = parser.parse_args()

    base, version = current_version()
    print(f"Next version: {version} (official base {base}, fork release #{version.rsplit('.', 1)[1]})")
    if args.dry_run:
        return 0

    if git("status", "--porcelain"):
        die("The worktree has uncommitted changes; commit them first.")
    branch = git("rev-parse", "--abbrev-ref", "HEAD")
    if branch == "HEAD":
        die("HEAD is detached; check out a branch first.")
    tag = f"v{version}"
    if git("tag", "-l", tag):
        die(f"Tag {tag} already exists.")
    if args.notes and args.notes_file:
        die("Use --notes or --notes-file, not both.")
    notes = args.notes
    if args.notes_file:
        notes = args.notes_file.read_text(encoding="utf-8")
    if notes is None:
        notes = release_notes(version, base)

    # The build reads android/VERSION; commit it before tagging so the tag names a clean tree.
    previous_version = VERSION_FILE.read_text(encoding="utf-8").strip() if VERSION_FILE.exists() else ""
    if previous_version != version:
        VERSION_FILE.write_text(version + "\n", encoding="utf-8")
        git("add", str(VERSION_FILE.relative_to(ROOT)))
        git("commit", "-m", f"Release {version}", "--", str(VERSION_FILE.relative_to(ROOT)))
        print(f"Committed VERSION {previous_version} -> {version}")
    elif git("status", "--porcelain"):
        die("The worktree has uncommitted changes; commit them first.")

    apk = build(version)
    verify_signature(apk)

    dist = ANDROID / "build/fork-release" / version
    if dist.exists():
        shutil.rmtree(dist)
    dist.mkdir(parents=True)
    asset_name = f"{ASSET_PREFIX}-{version}.apk"
    asset = dist / asset_name
    shutil.copy2(apk, asset)
    digest = hashlib.sha256(asset.read_bytes()).hexdigest()
    (dist / "SHA256SUMS.txt").write_text(f"{digest}  {asset_name}\n", encoding="utf-8")
    print(f"{asset_name}: {asset.stat().st_size} bytes, sha256 {digest}")

    git("tag", "-a", tag, "-m", tag)
    git("push", "origin", branch)
    git("push", "origin", f"refs/tags/{tag}")
    print(f"Pushed {branch} and {tag} to origin")

    repo = github_repo()
    token = github_token()
    if release_exists(repo, tag, token):
        die(f"GitHub release {tag} already exists.")

    created = api(
        "POST",
        f"https://api.github.com/repos/{repo}/releases",
        token,
        payload={
            "tag_name": tag,
            "target_commitish": branch,
            "name": f"OpenCode {version}",
            "body": notes,
            "draft": True,
            "prerelease": False,
        },
    )
    release_id = created["id"]
    print(f"Created draft release {tag} (#{release_id})")

    for path, content_type in ((asset, "application/vnd.android.package-archive"), (dist / "SHA256SUMS.txt", "text/plain")):
        query = urllib.parse.urlencode({"name": path.name})
        uploaded = api("POST", f"https://uploads.github.com/repos/{repo}/releases/{release_id}/assets?{query}", token, data=path.read_bytes(), content_type=content_type)
        print(f"Uploaded {path.name} ({uploaded.get('size', '?')} bytes)")

    published = api(
        "PATCH",
        f"https://api.github.com/repos/{repo}/releases/{release_id}",
        token,
        payload={"draft": False, "make_latest": "true"},
    )
    print(f"Published: {published.get('html_url', f'https://github.com/{repo}/releases/tag/{tag}')}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
