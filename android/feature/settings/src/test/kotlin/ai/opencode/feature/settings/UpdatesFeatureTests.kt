package ai.opencode.feature.settings

import ai.opencode.core.sharing.SharedStore
import ai.opencode.core.store.TestStore
import ai.opencode.core.testing.TestIsolationRule
import ai.opencode.feature.settings.serverdetails.OpenURLClient
import ai.opencode.feature.system.updates.UpdateClient
import ai.opencode.feature.system.updates.UpdateConfig
import ai.opencode.feature.system.updates.UpdateFrequency
import ai.opencode.feature.system.updates.UpdateKeys
import ai.opencode.feature.system.updates.UpdateRelease
import ai.opencode.feature.system.updates.UpdateState
import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.net.URI

/** Settings › Updates: the reducer mirrors the update client, forwards actions and saves options. */
class UpdatesFeatureTests {
    @get:Rule val isolation = TestIsolationRule()

    private val release = UpdateRelease(
        version = "0.9.20.2",
        notes = "Notes",
        apkUrl = "https://github.com/v-b7/opencode-mobile/releases/download/v0.9.20.2/opencode-android-0.9.20.2.apk",
        apkName = "opencode-android-0.9.20.2.apk",
        sha256 = "abcd",
        sizeBytes = 10,
    )

    private class FakeUpdateClient(
        override val supported: Boolean = true,
        override val currentVersion: String = "0.9.20.1",
        initial: UpdateState = UpdateState.Idle,
        initialLastCheck: Long = 0L,
    ) : UpdateClient {
        override val state = MutableStateFlow(initial)
        override val lastCheck = MutableStateFlow(initialLastCheck)
        val checks = mutableListOf<Boolean>()
        val downloaded = mutableListOf<UpdateRelease>()
        val installed = mutableListOf<UpdateState>()
        var reschedules = 0

        override suspend fun check(quiet: Boolean): UpdateRelease? {
            checks += quiet
            return null
        }

        override suspend fun checkIfDue(): UpdateRelease? = null
        override suspend fun downloadAndInstall(release: UpdateRelease) {
            downloaded += release
        }

        override suspend fun installPrepared(ready: UpdateState.ReadyToInstall) {
            installed += ready
        }

        override suspend fun reinstall(installing: UpdateState.Installing) {
            installed += installing
        }

        override fun reschedule() {
            reschedules++
        }

        override fun onInstallResult(intent: Intent) = Unit
    }

    @Test fun taskMirrorsTheClientAndFollowsItsChanges() = runTest {
        val shared = SettingsTestShared()
        val client = FakeUpdateClient(initial = UpdateState.Available(release), initialLastCheck = 1_000L)
        val store = TestStore(UpdatesFeature.State(), UpdatesFeature(), this) {
            this[SharedStore] = shared.store
            this[UpdateClient] = client
        }
        store.send(UpdatesFeature.Action.Task) {
            it.copy(supported = true, currentVersion = "0.9.20.1", status = UpdateState.Available(release), lastCheck = 1_000L)
        }
        // The flows emit their current values on subscribe; they match what Task already stored.
        runCurrent()
        store.skipReceivedActions()

        client.state.value = UpdateState.Downloading(release, 0.5f)
        store.receive(UpdatesFeature.Action.StatusChanged(UpdateState.Downloading(release, 0.5f))) {
            it.copy(status = UpdateState.Downloading(release, 0.5f))
        }
        client.lastCheck.value = 2_000L
        store.receive(UpdatesFeature.Action.LastCheckChanged(2_000L)) { it.copy(lastCheck = 2_000L) }
        store.skipInFlightEffects()
        store.finish()
    }

    @Test fun actionsCallTheClient() = runTest {
        val client = FakeUpdateClient()
        val store = TestStore(UpdatesFeature.State(supported = true), UpdatesFeature(), this) {
            this[SharedStore] = SharedStore.inMemory()
            this[UpdateClient] = client
        }

        store.send(UpdatesFeature.Action.CheckNow)
        store.send(UpdatesFeature.Action.DownloadAndInstall(release))
        store.send(UpdatesFeature.Action.InstallPrepared(UpdateState.ReadyToInstall(release)))
        store.send(UpdatesFeature.Action.Reinstall(UpdateState.Installing(release)))
        store.finish()
        assertEquals(listOf(false), client.checks)
        assertEquals(listOf(release), client.downloaded)
        assertEquals(listOf(UpdateState.ReadyToInstall(release), UpdateState.Installing(release)), client.installed)
    }

    @Test fun optionsPersistAndReschedule() = runTest {
        val shared = SettingsTestShared()
        val client = FakeUpdateClient()
        val store = TestStore(UpdatesFeature.State(), UpdatesFeature(), this) {
            this[SharedStore] = shared.store
            this[UpdateClient] = client
        }
        store.send(UpdatesFeature.Action.AutoCheckChanged(false)) { it.copy(autoCheck = false) }
        assertFalse(shared.get(UpdateKeys.autoCheck))
        store.send(UpdatesFeature.Action.FrequencyChanged(UpdateFrequency.Weekly)) { it.copy(frequency = UpdateFrequency.Weekly) }
        assertEquals(UpdateFrequency.Weekly, shared.get(UpdateKeys.frequency))
        store.send(UpdatesFeature.Action.NotifyChanged(false)) { it.copy(notify = false) }
        assertFalse(shared.get(UpdateKeys.notify))
        store.send(UpdatesFeature.Action.AutoDownloadChanged(true)) { it.copy(autoDownload = true) }
        assertTrue(shared.get(UpdateKeys.autoDownload))
        // Sending the same value again is a quiet no-op.
        store.send(UpdatesFeature.Action.AutoCheckChanged(false))
        store.finish()
        assertEquals(2, client.reschedules)
        assertFalse(shared.get(UpdateKeys.autoCheck))
    }

    @Test fun releasesLinkOpensTheReleasesPage() = runTest {
        val opened = mutableListOf<URI>()
        val store = TestStore(UpdatesFeature.State(), UpdatesFeature(), this) {
            this[SharedStore] = SharedStore.inMemory()
            this[OpenURLClient] = OpenURLClient { opened += it }
        }
        store.send(UpdatesFeature.Action.ReleasesOpened)
        store.finish()
        assertEquals(listOf(URI(UpdateConfig.releasesPage)), opened)
    }
}
