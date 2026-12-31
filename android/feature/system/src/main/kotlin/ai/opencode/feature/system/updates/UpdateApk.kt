package ai.opencode.feature.system.updates

import ai.opencode.core.strings.localized
import ai.opencode.feature.system.R
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Checks the downloaded APK before the system installer gets it. */
internal object UpdateApk {
    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHex()
    }

    /** The file matches the release's checksum, package and is signed like the installed app. */
    fun verify(context: Context, file: File, release: UpdateRelease) {
        val expected = release.sha256 ?: throw IOException(localized(R.string.system_updates_error_checksum_missing))
        if (sha256(file) != expected) throw IOException(localized(R.string.system_updates_error_checksum_mismatch))

        val pm = context.packageManager
        // Android 13 only fills signingInfo for an APK file when GET_SIGNATURES is asked for as well.
        @Suppress("DEPRECATION")
        val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        val archive = pm.getPackageArchiveInfo(file.absolutePath, flags)
            ?: throw IOException(localized(R.string.system_updates_error_not_apk))
        if (archive.packageName != context.packageName) throw IOException(localized(R.string.system_updates_error_wrong_app))
        val installed = pm.getPackageInfo(context.packageName, flags)
        val mine = signers(installed)
        val theirs = signers(archive)
        if (mine.isEmpty() || theirs.isEmpty() || mine != theirs) {
            throw IOException(localized(R.string.system_updates_error_wrong_key))
        }
    }

    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo): Set<String> {
        val signers = info.signingInfo?.apkContentsSigners?.takeIf { it.isNotEmpty() } ?: info.signatures
        return signers?.map { sha256(it.toByteArray()) }?.toSet().orEmpty()
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
