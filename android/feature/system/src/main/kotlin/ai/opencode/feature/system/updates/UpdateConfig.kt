package ai.opencode.feature.system.updates

import ai.opencode.core.sharing.SharedKey

/** Settings and bookkeeping of the in-app updater. */
object UpdateKeys {
    val autoCheck = SharedKey.appStorage("updates-auto-check", true)
    val frequency = SharedKey.appStorage("updates-frequency", UpdateFrequency.Daily)
    val notify = SharedKey.appStorage("updates-notify", true)
    val autoDownload = SharedKey.appStorage("updates-auto-download", false)
    val lastCheck = SharedKey.appStorage("updates-last-check", 0L)
    val notifiedVersion = SharedKey.appStorage("updates-notified-version", "")
}

/** Where the updater looks for releases and where downloads live. */
object UpdateConfig {
    const val REPO = "v-b7/opencode-mobile"
    const val API_LATEST = "https://api.github.com/repos/$REPO/releases/latest"
    const val WEB_LATEST = "https://github.com/$REPO/releases/latest"
    val releasesPage: String = "https://github.com/$REPO/releases"
    const val SUMS_NAME = "SHA256SUMS.txt"
    const val APK_FALLBACK_NAME = "opencode-android.apk"
    const val UPDATE_DIR = "updates"
    const val USER_AGENT = "OpenCode"

    fun apkName(version: String) = "opencode-android-$version.apk"
}

/** "0.9.20.2" is newer than "0.9.20.1"; a trailing "-…" pre-release suffix is ignored. */
fun isNewerVersion(candidate: String, current: String): Boolean {
    fun parts(version: String) = version.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    val candidateParts = parts(candidate)
    val currentParts = parts(current)
    for (index in 0 until maxOf(candidateParts.size, currentParts.size)) {
        val a = candidateParts.getOrElse(index) { 0 }
        val b = currentParts.getOrElse(index) { 0 }
        if (a != b) return a > b
    }
    return false
}
