package ai.opencode.feature.system.updates

import kotlinx.serialization.Serializable

/** A GitHub release of this fork that can update the app. */
@Serializable
data class UpdateRelease(
    val version: String,
    val notes: String = "",
    val apkUrl: String,
    val apkName: String,
    val sha256: String? = null,
    val sizeBytes: Long = 0L,
    val pageUrl: String = "",
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: UpdateRelease) : UpdateState
    data class Downloading(val release: UpdateRelease, val progress: Float) : UpdateState
    data class ReadyToInstall(val release: UpdateRelease, val note: String? = null) : UpdateState
    data class Installing(val release: UpdateRelease) : UpdateState
    data class Failed(val message: String) : UpdateState
}

/** How often automatic checks run; saved by name. */
@Serializable
enum class UpdateFrequency(val hours: Long) {
    Daily(24),
    Weekly(24 * 7),
}
