# TODO

- [ ] Check what new features the other forks have added
- [ ] Mark working tabs with a different color

## What differs from the official build (fork checklist)

- [ ] **Push notifications** — broken unless configured: FCM is bound to package `ai.opencode.mobilecode` + official signing cert (committed `firebase.xml`, project `opencode-android-push`). Toggle still shows, but token fetch fails and registration silently never happens. Needs own Firebase project + own relay deploy + `RELAY_URL` change; or remove `firebase.xml` so notifications hide cleanly.
- [ ] **In-app updater** — none exists in the official build either. Official updates come from Play auto-update or a newer GitHub APK; a fork is manual rebuild + reinstall only. Same applicationId + own key: Play can't update it and the official sideload APK can't install over it (signature mismatch).
- [ ] **App Links** — `https://opencode.ai/pair` won't verify for a fork's signing cert (`assetlinks.json` lists official certs only); opens browser/official app. `opencode://` and `opencode-ios://` work (chooser if both apps installed). In-app QR pairing unaffected.
- [ ] **Internal build classification** — sideloaded builds (installer ≠ `com.android.vending`) count as internal: diagnostics journal records runs, Developer Mode unlocks problem-report / voice-log uploads. Same as the official GitHub APK; differs from the Play build.
- [ ] **Developer Mode uploads** — still go to Anomaly's log server (`https://opencode-voice-logs.anomalyco.workers.dev`); change `DeveloperModeUploads.BASE` or disable for a fork.
- [ ] **Nothing lost** — no Play Billing, no Play Integrity, no Crashlytics, Firebase Analytics disabled. Voice, sessions/pairing, media, widgets, quick-settings tiles, AppSearch/shortcuts, What's New, translations, settings all work identically.
