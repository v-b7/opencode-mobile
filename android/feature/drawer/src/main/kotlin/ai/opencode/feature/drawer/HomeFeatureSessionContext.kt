package ai.opencode.feature.drawer

import ai.opencode.core.dependencies.dependency
import ai.opencode.core.sharing.shared
import ai.opencode.core.store.Effect
import ai.opencode.core.store.Reduced
import ai.opencode.core.store.cancellable
import ai.opencode.feature.composer.modelpicker.ModelDisplayNames
import ai.opencode.server.OpenCodeClient
import ai.opencode.server.model.OpenCodeContextReading
import ai.opencode.server.model.model
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/*
 * Fork: drawer-row context reads and the model catalog their context limits and labels need.
 * Reads run a few at a time while the drawer is open, skip the open session, and stop whenever a
 * foreground transcript read or the connection needs the room.
 */

private data class ContextTarget(val sessionID: String, val updatedAt: Instant)

internal fun HomeFeature.reduceSessionContext(state: HomeFeature.State, action: HomeFeature.Action): HomeReduced = when (action) {
    is HomeFeature.Action.SessionContextStatsFetched -> {
        if (action.serverID != state.server.persistenceID) return Reduced(state)
        if (action.sessionID !in state.sessionContextReads) return Reduced(state)
        var s = state.copy(sessionContextReads = state.sessionContextReads - action.sessionID)
        val current = state.sessionContextStats[action.sessionID]
        when (val reading = action.reading) {
            is OpenCodeContextReading.Measured -> {
                if (current == null || current.updatedAt <= action.updatedAt) {
                    val usage = reading.usage
                    val limit = s.knownContextLimit(
                        usage.model,
                        fallback = current?.takeIf { it.model.sameModel(usage.model) }?.contextLimit,
                    )
                    val stats = SessionContextStats(
                        updatedAt = action.updatedAt,
                        tokens = usage.tokens,
                        contextLimit = limit,
                        tokensPerSecond = usage.tokensPerSecond?.takeIf { it > 0.0 && it.isFinite() },
                        model = usage.model,
                    )
                    val next = state.sessionContextStats + (action.sessionID to stats)
                    s = s.copy(sessionContextStats = next)
                    SessionContextStatsStore.save(s.server.persistenceID, next)
                }
            }
            OpenCodeContextReading.Empty -> {
                if (current != null && current.updatedAt <= action.updatedAt) {
                    val next = state.sessionContextStats - action.sessionID
                    s = s.copy(sessionContextStats = next)
                    SessionContextStatsStore.save(s.server.persistenceID, next)
                }
            }
            OpenCodeContextReading.Inconclusive -> Unit
        }
        Reduced(s)
    }

    is HomeFeature.Action.SessionContextCatalogLoaded -> {
        if (action.serverID != state.server.persistenceID || action.models.isEmpty()) return Reduced(state)
        var s = state.copy(sessionContextCatalogLoaded = true, sessionContextModels = action.models)
        val namesKey = ModelDisplayNames.modelDisplayNamesByServer
        val remembered = shared(namesKey).value[action.serverID]
        val names = (remembered ?: ModelDisplayNames()).remember(action.models)
        if (names.entries.isNotEmpty() && remembered != names) {
            shared(namesKey).update { it + (action.serverID to names) }
        }
        var stats = s.sessionContextStats
        var changed = false
        for ((id, entry) in s.sessionContextStats) {
            if (entry.contextLimit != null) continue
            val limit = action.models.model(entry.model)?.contextLimit ?: continue
            stats = stats + (id to entry.copy(contextLimit = limit))
            changed = true
        }
        if (changed) {
            s = s.copy(sessionContextStats = stats)
            SessionContextStatsStore.save(action.serverID, stats)
        }
        Reduced(s)
    }

    else -> Reduced(state)
}

/**
 * Starts context reads for the drawer's listed sessions whose cached stats don't match their
 * current stamp, plus this server's model catalog when it isn't loaded yet.
 */
internal fun HomeFeature.startSessionContextReads(state: HomeFeature.State): HomeReduced {
    if (!state.isConnected || state.isInitialTranscriptInFlight || !state.isDrawerOpen) return Reduced(state)
    val openID = state.sessionDetail?.session?.id
    val candidates = state.visibleSessions.filter { session ->
        session.parentID == null && !session.isArchived && session.id !in state.recentlyDeletedIDs &&
            session.id != openID && session.model != null
    }
    val targets = candidates
        .filter { session ->
            session.id !in state.sessionContextReads &&
                state.sessionContextStats[session.id]?.updatedAt != session.updatedAt
        }
        .map { ContextTarget(it.id, it.updatedAt) }
    val loadCatalog = !state.sessionContextCatalogLoaded && candidates.isNotEmpty()
    if (targets.isEmpty() && !loadCatalog) return Reduced(state)

    val server = state.server
    val serverID = server.persistenceID
    val client = dependency(OpenCodeClient)
    val s = if (targets.isEmpty()) state else state.copy(sessionContextReads = state.sessionContextReads + targets.map { it.sessionID })
    val effect = Effect.run<HomeFeature.Action> { send ->
        coroutineScope {
            if (loadCatalog) {
                launch {
                    val models = try {
                        client.modelCatalog(server, null).models
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Exception) {
                        null
                    }
                    if (!models.isNullOrEmpty() && currentCoroutineContext().isActive) {
                        send(HomeFeature.Action.SessionContextCatalogLoaded(serverID, models))
                    }
                }
            }
            if (targets.isNotEmpty()) {
                val permits = Semaphore(HomeFeature.sessionContextFetchConcurrency)
                for (target in targets) {
                    launch {
                        permits.withPermit {
                            if (!currentCoroutineContext().isActive) return@withPermit
                            val reading = try {
                                client.contextUsage(server, target.sessionID)
                            } catch (cancellation: CancellationException) {
                                throw cancellation
                            } catch (_: Exception) {
                                OpenCodeContextReading.Inconclusive
                            }
                            if (currentCoroutineContext().isActive) {
                                send(HomeFeature.Action.SessionContextStatsFetched(serverID, target.sessionID, target.updatedAt, reading))
                            }
                        }
                    }
                }
            }
        }
    }.cancellable(HomeFeature.CancelID.SessionContextStats)
    return Reduced(s, effect)
}
