# TODO

- [ ] Check what new features the other forks have added
- [x] Mark working tabs with a different color (working session rows in the drawer: green row tint + green title + green ring)

## What differs from the official build (fork checklist)

- [ ] **Push notifications** — broken unless configured: FCM is bound to package `ai.opencode.mobilecode` + official signing cert (committed `firebase.xml`, project `opencode-android-push`). Toggle still shows, but token fetch fails and registration silently never happens. Needs own Firebase project + own relay deploy + `RELAY_URL` change; or remove `firebase.xml` so notifications hide cleanly.
- [x] **In-app updater** — official has none; this fork now updates itself from its GitHub Releases (`v-b7/opencode-mobile`, `opencode-android-<version>.apk` + `SHA256SUMS.txt`): Settings → Updates, auto-check on launch + daily/weekly WorkManager, notification, Wi-Fi auto-download. Release builds only (`com.vfb.opencode`); debug builds (`com.vfb.opencode.debug`) don't update in place. Built locally with `android/scripts/publish-release.py` (see `android/docs/fork-releasing.md`); no GitHub Actions.
- [ ] **App Links** — `https://opencode.ai/pair` won't verify for a fork's signing cert (`assetlinks.json` lists official certs only); opens browser/official app. `opencode://` and `opencode-ios://` work (chooser if both apps installed). In-app QR pairing unaffected.
- [ ] **Internal build classification** — sideloaded builds (installer ≠ `com.android.vending`) count as internal: diagnostics journal records runs, Developer Mode unlocks problem-report / voice-log uploads. Same as the official GitHub APK; differs from the Play build.
- [ ] **Developer Mode uploads** — still go to Anomaly's log server (`https://opencode-voice-logs.anomalyco.workers.dev`); change `DeveloperModeUploads.BASE` or disable for a fork.
- [ ] **Nothing lost** — no Play Billing, no Play Integrity, no Crashlytics, Firebase Analytics disabled. Voice, sessions/pairing, media, widgets, quick-settings tiles, AppSearch/shortcuts, What's New, translations, settings all work identically.

## Fork GitHub releases + in-app updates (agreed plan)

- [x] Fork app id `com.vfb.opencode` (installs beside official; `com.vfb.opencode.debug` for debug); red launcher icon background (`#D32F2F`)
- [x] Version `X.Y.Z.N`: `X.Y.Z` from the official `android/v*` tag, `N` fork release counter (`android/VERSION`, versionCode derived)
- [x] Local signed release build: signing from `~/.config/opencode/android-release-keystore.properties`, sideload release settings (debuggable, no R8)
- [x] Local publish script (no GitHub Actions): `android/scripts/publish-release.py` — VERSION commit, `:app:assembleRelease`, apksigner cert check, tag + push, GitHub Release (APK + `SHA256SUMS.txt`) via GitHub API (GCM credential)
- [x] In-app updater (Kinostash's full set): GitHub latest-release check with web fallback, SHA-256 + signer verification, resumable download, `PackageInstaller` install; auto-check daily/weekly, notification, Wi-Fi auto-download
- [x] Settings row → Updates page (version, last checked, Check now, status/actions, release notes link, update toggles)
- [ ] New UI strings translated (`scripts/translate.py all` needs the opencode CLI; strings show in English until then)
- [x] First releases published: `v0.9.20.1` (installed on Pixel 4) and `v0.9.20.2`; in-app update 0.9.20.1 → 0.9.20.2 verified on the Pixel 4 (Check Now → Download & Install → system confirm → 0.9.20.2, data kept; red icon, unknown-sources prompt, Install Again after cancel, dark/light Updates page)
