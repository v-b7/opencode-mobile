package ai.opencode.feature.system.updates

import ai.opencode.core.dependencies.AppContext
import ai.opencode.core.dependencies.DependencyKey
import ai.opencode.core.dependencies.dependency
import ai.opencode.core.sharing.shared
import ai.opencode.core.strings.localized
import ai.opencode.feature.system.R
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Self-updates the release app from this fork's GitHub Releases: checks the latest release,
 * downloads it with resume, verifies checksum and signer, and hands it to the system installer
 * ([UpdateInstaller]). The `.debug` build has its own package name, so updates don't apply to it.
 */
interface UpdateClient {
    val supported: Boolean
    val currentVersion: String
    val state: StateFlow<UpdateState>
    val lastCheck: StateFlow<Long>

    /** Look for a newer release. [quiet] keeps the state as it was when there is nothing new. */
    suspend fun check(quiet: Boolean = false): UpdateRelease?

    /** Automatic check (app launch / background worker), following Settings → Updates. */
    suspend fun checkIfDue(): UpdateRelease?

    suspend fun downloadAndInstall(release: UpdateRelease)
    suspend fun installPrepared(ready: UpdateState.ReadyToInstall)
    suspend fun reinstall(installing: UpdateState.Installing)

    /** Reschedules (or cancels) the background check from the saved options. */
    fun reschedule()

    fun onInstallResult(intent: Intent)

    companion object Key : DependencyKey<UpdateClient> {
        override val liveValue: UpdateClient by lazy { LiveUpdateClient(dependency(AppContext)) }

        override val testValue: UpdateClient = object : UpdateClient {
            override val supported = false
            override val currentVersion = "0.0.0"
            override val state: StateFlow<UpdateState> = MutableStateFlow(UpdateState.Idle)
            override val lastCheck: StateFlow<Long> = MutableStateFlow(0L)
            override suspend fun check(quiet: Boolean): UpdateRelease? = null
            override suspend fun checkIfDue(): UpdateRelease? = null
            override suspend fun downloadAndInstall(release: UpdateRelease) = Unit
            override suspend fun installPrepared(ready: UpdateState.ReadyToInstall) = Unit
            override suspend fun reinstall(installing: UpdateState.Installing) = Unit
            override fun reschedule() = Unit
            override fun onInstallResult(intent: Intent) = Unit
        }
    }
}

internal class LiveUpdateClient(private val context: Context) : UpdateClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
    private val releases = GitHubReleases(http)
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    override val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val _lastCheck = MutableStateFlow(shared(UpdateKeys.lastCheck).value)
    override val lastCheck: StateFlow<Long> = _lastCheck.asStateFlow()

    override val supported: Boolean = !context.packageName.endsWith(".debug")

    override val currentVersion: String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0)).versionName
    }.getOrNull() ?: "0.0.0"

    init {
        scope.launch { restoreCached() }
    }

    // --- Cache: a verified download survives a dismissed install dialog and app restarts --------

    private fun dir(): File = File(context.noBackupFilesDir, UpdateConfig.UPDATE_DIR)
    private fun cachedFile(release: UpdateRelease): File = File(dir(), release.apkName)
    private fun cacheMeta(): File = File(dir(), CACHE_META)

    private fun saveCached(release: UpdateRelease) {
        runCatching {
            dir().mkdirs()
            cacheMeta().writeText(json.encodeToString(UpdateRelease.serializer(), release))
        }
    }

    private fun cachedRelease(): UpdateRelease? = runCatching {
        if (!cacheMeta().isFile) null else json.decodeFromString(UpdateRelease.serializer(), cacheMeta().readText())
    }.getOrNull()

    private fun cachedReady(version: String? = null): UpdateState.ReadyToInstall? {
        val release = cachedRelease() ?: return null
        if (version != null && release.version != version) return null
        val file = cachedFile(release)
        return if (file.isFile && file.length() > 0) UpdateState.ReadyToInstall(release) else null
    }

    private fun restoreCached() {
        val release = cachedRelease() ?: return
        if (!isNewerVersion(release.version, currentVersion)) {
            dir().deleteRecursively()
            return
        }
        cachedReady()?.let { ready -> _state.value = ready }
    }

    /** A copy of [release] already downloaded and verified, so it isn't downloaded again. */
    private fun reusable(release: UpdateRelease): UpdateState.ReadyToInstall? {
        val ready = cachedReady(release.version) ?: return null
        return ready.copy(release = release).takeIf { runCatching { UpdateApk.verify(context, cachedFile(release), release) }.isSuccess }
    }

    // --- Check ---------------------------------------------------------------------------------

    override suspend fun check(quiet: Boolean): UpdateRelease? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!supported) return@withLock null
            if (!quiet) _state.value = UpdateState.Checking
            val now = System.currentTimeMillis()
            shared(UpdateKeys.lastCheck).set(now)
            _lastCheck.value = now
            val previous = _state.value
            try {
                val release = releases.latest()
                if (release != null && isNewerVersion(release.version, currentVersion)) {
                    _state.value = reusable(release) ?: UpdateState.Available(release)
                    release
                } else {
                    if (!quiet) _state.value = UpdateState.UpToDate
                    null
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                val ready = cachedReady()
                when {
                    ready != null -> {
                        _state.value = ready.copy(note = localized(R.string.system_updates_offline_ready))
                        ready.release
                    }
                    quiet -> {
                        _state.value = previous
                        null
                    }
                    else -> {
                        _state.value = UpdateState.Failed(localized(R.string.system_updates_error_check, error.message ?: error.javaClass.simpleName))
                        null
                    }
                }
            }
        }
    }

    override suspend fun checkIfDue(): UpdateRelease? {
        if (!supported) return null
        if (!shared(UpdateKeys.autoCheck).value) return null
        val last = shared(UpdateKeys.lastCheck).value
        val interval = shared(UpdateKeys.frequency).value.hours * 60 * 60 * 1000
        if (System.currentTimeMillis() - last < interval) return null
        val release = check(quiet = true) ?: return null
        if (shared(UpdateKeys.autoDownload).value && isUnmetered()) prepare(release)
        return release
    }

    private fun isUnmetered(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    // --- Download + install --------------------------------------------------------------------

    /** Download and verify without installing (Wi-Fi auto-download). */
    private suspend fun prepare(release: UpdateRelease): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                reusable(release)?.let { ready -> _state.value = ready; return@withLock true }
                _state.value = UpdateState.Downloading(release, 0f)
                val file = download(release)
                UpdateApk.verify(context, file, release)
                saveCached(release)
                _state.value = UpdateState.ReadyToInstall(release)
                true
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                _state.value = UpdateState.Available(release)
                false
            }
        }
    }

    override suspend fun downloadAndInstall(release: UpdateRelease) = withContext(Dispatchers.IO) {
        mutex.withLock { downloadAndInstallLocked(release) }
    }

    private suspend fun downloadAndInstallLocked(release: UpdateRelease) {
        try {
            val file = reusable(release)?.let { cachedFile(release) } ?: run {
                _state.value = UpdateState.Downloading(release, 0f)
                val downloaded = download(release)
                UpdateApk.verify(context, downloaded, release)
                downloaded
            }
            saveCached(release)
            _state.value = UpdateState.Installing(release)
            UpdateInstaller.install(context, file)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            _state.value = UpdateState.Failed(error.message ?: error.javaClass.simpleName)
        }
    }

    override suspend fun installPrepared(ready: UpdateState.ReadyToInstall) = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val file = cachedFile(ready.release)
                if (!file.isFile) {
                    downloadAndInstallLocked(ready.release)
                    return@withLock
                }
                UpdateApk.verify(context, file, ready.release)
                _state.value = UpdateState.Installing(ready.release)
                UpdateInstaller.install(context, file)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                _state.value = UpdateState.Failed(error.message ?: error.javaClass.simpleName)
            }
        }
    }

    override suspend fun reinstall(installing: UpdateState.Installing) =
        installPrepared(UpdateState.ReadyToInstall(installing.release))

    override fun reschedule() = UpdateScheduler.schedule(context)

    /** Downloads [release]; a download cut short earlier continues where it stopped. */
    private fun download(release: UpdateRelease): File {
        val dir = dir().apply { mkdirs() }
        val out = File(dir, release.apkName)
        val part = File(dir, release.apkName + ".part")
        dir.listFiles()?.filter { it.name != part.name && it.name != CACHE_META && it.name != out.name }?.forEach { it.deleteRecursively() }
        if (out.exists()) out.delete()
        val have = if (part.isFile) part.length() else 0L
        val request = Request.Builder().url(release.apkUrl).header("User-Agent", UpdateConfig.USER_AGENT)
            .apply { if (have > 0) header("Range", "bytes=$have-") }
            .build()
        http.newCall(request).execute().use { response ->
            // 416: the partial file is already complete.
            if (response.code != 416) {
                if (!response.isSuccessful) throw IOException(localized(R.string.system_updates_error_download, response.code))
                val resume = have > 0 && response.code == 206
                val body = response.body ?: throw IOException(localized(R.string.system_updates_error_empty_download))
                val total = body.contentLength().takeIf { it > 0 }?.let { if (resume) it + have else it } ?: release.sizeBytes
                var done = if (resume) have else 0L
                var lastProgress = 0L
                body.byteStream().use { input ->
                    FileOutputStream(part, resume).use { output ->
                        val buffer = ByteArray(1 shl 16)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            done += read
                            val now = System.currentTimeMillis()
                            if (total > 0 && now - lastProgress > 200) {
                                lastProgress = now
                                _state.value = UpdateState.Downloading(release, (done.toFloat() / total).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
            }
        }
        if (!part.renameTo(out)) throw IOException(localized(R.string.system_updates_error_save))
        return out
    }

    // --- System installer result ---------------------------------------------------------------

    override fun onInstallResult(intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // The system asks to confirm the update (and, the first time, to allow installs from OpenCode).
                val confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { runCatching { context.startActivity(it) } }
            }
            PackageInstaller.STATUS_SUCCESS -> _state.value = UpdateState.Idle // the app is being replaced
            else -> {
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                    ?: localized(R.string.system_updates_install_status, status)
                if (status == PackageInstaller.STATUS_FAILURE_ABORTED) backToReady(localized(R.string.system_updates_install_cancelled))
                else backToReady(localized(R.string.system_updates_install_failed, message))
            }
        }
    }

    /** The installer was cancelled or failed: keep the downloaded file and offer to install again. */
    private fun backToReady(note: String) {
        val current = _state.value
        val ready = (current as? UpdateState.Installing)
            ?.let { UpdateState.ReadyToInstall(it.release, note) }
            ?.takeIf { cachedFile(it.release).isFile }
            ?: cachedReady()?.copy(note = note)
        _state.value = ready ?: UpdateState.Failed(note)
    }

    private companion object {
        const val CACHE_META = "cached-release.json"
    }
}
