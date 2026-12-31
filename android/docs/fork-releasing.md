# Fork releases (GitHub)

The fork publishes signed APKs on GitHub instead of Google Play, and the app updates itself from
those releases (Settings → Updates). No GitHub Actions are involved: the release is built and
uploaded from a developer's machine.

## Branches

`dev` mirrors upstream `dev` and is never committed to. Fork work and fork releases happen on
`vfb`; `scripts/publish-release.py` pushes whichever branch it runs on, so run it from `vfb`.

Sync locally before starting fork work or a release:

```powershell
git fetch upstream                         # not --tags: it clashes with the local android/dev-latest tag
git switch dev
git merge --ff-only upstream/dev
git push origin dev
git switch vfb
git merge dev
```

Resolve conflicts on `vfb` only. `git fetch upstream` also fetches the official `android/vX.Y.Z`
tags reachable from upstream `dev`.

## Versioning

`android/VERSION` is `X.Y.Z.N`: `X.Y.Z` is the newest official `android/vX.Y.Z` tag reachable from
HEAD (so it follows upstream), and `N` counts this fork's releases on that base. `versionName` is
that string; `versionCode` is derived from it (`major*1_000_000 + minor*10_000 + patch*100 + N`).
Debug builds add `-debug` to the name and `.debug` to the package (`com.vfb.opencode.debug`); the
release package is `com.vfb.opencode`.

## One-time setup

- The shared release key (`~/.config/opencode/android-release.keystore` + `android-release-keystore.properties`,
  alias `release`) signs release builds. `scripts/publish-release.py` checks the APK's signer is that
  key (SHA-256 `EB:C0:9D:C3:CB:E9:14:E8:DE:49:01:8A:D4:A5:36:62:6F:F4:F6:5D:32:C2:39:56:76:F2:7F:8D:FC:58:3B:89`).
- Gradle needs a JDK 17 toolchain. Point Gradle at one in `~/.gradle/gradle.properties`:
  `org.gradle.java.installations.paths=<path to jdk17>`.
- GitHub API auth comes from `GITHUB_TOKEN` / `GH_TOKEN`, or the `github.com` credential already in
  Git Credential Manager. The token is never printed.

## Publishing

```powershell
python android/scripts/publish-release.py --dry-run    # print the next version
python android/scripts/publish-release.py              # VERSION commit, build, tag, push, GitHub Release
python android/scripts/publish-release.py --notes "…"  # custom notes (default: commits since the last release)
```

The script must run on a clean worktree. It:

1. bumps `android/VERSION` and commits it;
2. runs `:app:assembleRelease` (signed with the shared key; release is debuggable and unminified
   for sideload distribution);
3. checks the signer certificate with `apksigner`;
4. tags `vX.Y.Z.N` and pushes the current branch (run from `vfb`) and the tag to `origin`;
5. creates a GitHub Release with `opencode-android-X.Y.Z.N.apk` and `SHA256SUMS.txt`.

To move to a newer official version, sync `dev` from upstream and merge `dev` into `vfb` (see
Branches); the next release picks up the new `android/vX.Y.Z` tag and starts its counter at `.1`.

## How the app updates

`ai.opencode.feature.system.updates.UpdateClient` checks
`https://api.github.com/repos/v-b7/opencode-mobile/releases/latest` (falling back to the
`github.com/…/releases/latest` redirect when the unauthenticated API is rate-limited), downloads
`opencode-android-<version>.apk` into `noBackupFilesDir/updates` (resumable), verifies its SHA-256
and that the APK's package name and signer match the installed app, then hands it to the system
installer. Android asks to confirm every install; the first time it also asks to allow installs
from OpenCode. The download is kept across cancelled dialogs, so Install can be tapped again
without downloading twice.

Settings → Updates has Check Now, the state and its action (Download & Install / Install / Install
Again / Try Again), Release Notes & All Versions, and the automatic options: check on launch and in
the background (daily or weekly, WorkManager), a notification per new version, and Wi-Fi-only
auto-download. Debug builds (`com.vfb.opencode.debug`) don't update in place: their package name
differs from the release APK's.
