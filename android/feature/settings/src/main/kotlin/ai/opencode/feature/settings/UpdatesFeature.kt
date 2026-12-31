package ai.opencode.feature.settings

import ai.opencode.core.dependencies.AppContext
import ai.opencode.core.dependencies.dependency
import ai.opencode.core.sharing.SharedKey
import ai.opencode.core.sharing.shared
import ai.opencode.core.store.Effect
import ai.opencode.core.store.Reduced
import ai.opencode.core.store.Reducer
import ai.opencode.core.store.cancellable
import ai.opencode.feature.settings.serverdetails.OpenURLClient
import ai.opencode.feature.system.updates.UpdateClient
import ai.opencode.feature.system.updates.UpdateConfig
import ai.opencode.feature.system.updates.UpdateFrequency
import ai.opencode.feature.system.updates.UpdateKeys
import ai.opencode.feature.system.updates.UpdateRelease
import ai.opencode.feature.system.updates.UpdateScheduler
import ai.opencode.feature.system.updates.UpdateState
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import java.net.URI

/** Settings › Updates: the app's GitHub release channel, its state and its options. */
class UpdatesFeature : Reducer<UpdatesFeature.State, UpdatesFeature.Action> {
    data class State(
        val supported: Boolean = false,
        val currentVersion: String = "",
        val status: UpdateState = UpdateState.Idle,
        val lastCheck: Long = 0L,
        val autoCheck: Boolean = true,
        val frequency: UpdateFrequency = UpdateFrequency.Daily,
        val notify: Boolean = true,
        val autoDownload: Boolean = false,
    )

    sealed interface Action {
        data object Task : Action
        data class StatusChanged(val status: UpdateState) : Action
        data class LastCheckChanged(val lastCheck: Long) : Action
        data object CheckNow : Action
        data class DownloadAndInstall(val release: UpdateRelease) : Action
        data class InstallPrepared(val ready: UpdateState.ReadyToInstall) : Action
        data class Reinstall(val installing: UpdateState.Installing) : Action
        data class AutoCheckChanged(val on: Boolean) : Action
        data class FrequencyChanged(val frequency: UpdateFrequency) : Action
        data class NotifyChanged(val on: Boolean) : Action
        data class AutoDownloadChanged(val on: Boolean) : Action
        data object ReleasesOpened : Action
    }

    private fun <T> setShared(key: SharedKey<T>, next: T): Boolean {
        val current = shared(key)
        if (current.value == next) return false
        current.set(next)
        return true
    }

    override fun reduce(state: State, action: Action): Reduced<State, Action> = when (action) {
        Action.Task -> {
            val client = dependency(UpdateClient)
            Reduced(
                state.copy(
                    supported = client.supported,
                    currentVersion = client.currentVersion,
                    status = client.state.value,
                    lastCheck = client.lastCheck.value,
                    autoCheck = shared(UpdateKeys.autoCheck).value,
                    frequency = shared(UpdateKeys.frequency).value,
                    notify = shared(UpdateKeys.notify).value,
                    autoDownload = shared(UpdateKeys.autoDownload).value,
                ),
                Effect.run<Action> { send ->
                    merge(
                        client.state.map { Action.StatusChanged(it) },
                        client.lastCheck.map { Action.LastCheckChanged(it) },
                    ).collect { send(it) }
                }.cancellable(OBSERVE, cancelInFlight = true),
            )
        }
        is Action.StatusChanged -> Reduced(state.copy(status = action.status))
        is Action.LastCheckChanged -> Reduced(state.copy(lastCheck = action.lastCheck))
        Action.CheckNow -> Reduced(state, Effect.run { dependency(UpdateClient).check() })
        is Action.DownloadAndInstall -> Reduced(state, Effect.run { dependency(UpdateClient).downloadAndInstall(action.release) })
        is Action.InstallPrepared -> Reduced(state, Effect.run { dependency(UpdateClient).installPrepared(action.ready) })
        is Action.Reinstall -> Reduced(state, Effect.run { dependency(UpdateClient).reinstall(action.installing) })
        is Action.AutoCheckChanged ->
            if (!setShared(UpdateKeys.autoCheck, action.on)) {
                Reduced(state)
            } else {
                Reduced(
                    state.copy(autoCheck = action.on),
                    Effect.run { UpdateScheduler.schedule(dependency(AppContext)) },
                )
            }
        is Action.FrequencyChanged ->
            if (!setShared(UpdateKeys.frequency, action.frequency)) {
                Reduced(state)
            } else {
                Reduced(
                    state.copy(frequency = action.frequency),
                    Effect.run { UpdateScheduler.schedule(dependency(AppContext)) },
                )
            }
        is Action.NotifyChanged ->
            if (setShared(UpdateKeys.notify, action.on)) Reduced(state.copy(notify = action.on)) else Reduced(state)
        is Action.AutoDownloadChanged ->
            if (setShared(UpdateKeys.autoDownload, action.on)) Reduced(state.copy(autoDownload = action.on)) else Reduced(state)
        Action.ReleasesOpened -> Reduced(state, Effect.run { dependency(OpenURLClient).open(URI(UpdateConfig.releasesPage)) })
    }

    private companion object {
        const val OBSERVE = "updates-observe"
    }
}
