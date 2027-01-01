package ai.opencode.feature.drawer

import ai.opencode.core.dependencies.Clock
import ai.opencode.core.dependencies.ImmediateClock
import ai.opencode.core.testing.eventually
import ai.opencode.core.testing.TestIsolationRule
import ai.opencode.feature.composer.modelpicker.ModelDisplayNames
import ai.opencode.feature.drawer.HomeFeature.Action
import ai.opencode.feature.drawer.HomeFeatureTestSupport.LockIsolated
import ai.opencode.feature.drawer.HomeFeatureTestSupport.append
import ai.opencode.feature.drawer.HomeFeatureTestSupport.client
import ai.opencode.feature.drawer.HomeFeatureTestSupport.date
import ai.opencode.feature.drawer.HomeFeatureTestSupport.homeTest
import ai.opencode.feature.drawer.HomeFeatureTestSupport.increment
import ai.opencode.feature.drawer.HomeFeatureTestSupport.session
import ai.opencode.feature.drawer.HomeFeatureTestSupport.snapshot
import ai.opencode.server.OpenCodeClient
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.model.OpenCodeContextReading
import ai.opencode.server.model.OpenCodeContextUsage
import ai.opencode.server.model.OpenCodeModel
import ai.opencode.server.model.OpenCodeModelCatalog
import ai.opencode.server.model.OpenCodeModelRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Fork: drawer-row context reads, their model catalog, cache rules and cancellation. */
class HomeFeatureSessionContextTests {
    @get:Rule val isolation = TestIsolationRule()

    private val server = OpenCodeServer(url = "http://localhost:9", username = "", password = "")
    private val ref = OpenCodeModelRef(id = "claude-opus-5-5", providerID = "anthropic", variant = "high")
    private val model = OpenCodeModel(
        modelID = "claude-opus-5-5",
        providerID = "anthropic",
        name = "Claude Opus 5.5",
        contextLimit = 200_000,
        variants = listOf("high"),
    )

    @Test
    fun openingTheDrawerReadsListedSessionsAndCatalogAndPersistsTheResult() = homeTest { h ->
        val listed = session("ses_1", updatedAt = date(100), model = ref)
        val open = session("open", updatedAt = date(100), model = ref)
        val noModel = session("no_model", updatedAt = date(100))
        val archived = session("archived", updatedAt = date(100), model = ref).copy(archivedMilliseconds = 1)
        val subagent = session("sub", updatedAt = date(100), parentID = listed.id, model = ref)
        val state = h.state {
            HomeFeature.State(server, snapshot(listOf(listed, open, noModel, archived, subagent)))
                .openingDetail(open, cachedItems = emptyList())
        }
        val reads = LockIsolated<List<String>>(emptyList())
        val catalogReads = LockIsolated(0)
        val store = h.store(state) {
            this[Clock] = ImmediateClock()
            this[OpenCodeClient] = client {
                copy(
                    transcript = { _, _, _ -> emptyList() },
                    modelCatalog = { _, _ ->
                        catalogReads.increment()
                        OpenCodeModelCatalog(models = listOf(model), defaultModel = model)
                    },
                    contextUsage = { _, id ->
                        reads.append(id)
                        OpenCodeContextReading.Measured(OpenCodeContextUsage(tokens = 62_000, model = ref, tokensPerSecond = 42.4))
                    },
                )
            }
        }
        store.exhaustive = false
        store.send(Action.SessionDrawerArrived(isOpen = true))

        var sawStats = false
        var sawCatalog = false
        while (!sawStats || !sawCatalog) {
            store.receive(
                { it is Action.SessionContextStatsFetched || it is Action.SessionContextCatalogLoaded },
                "context read response",
            )
            sawStats = store.state.sessionContextStats.containsKey(listed.id)
            sawCatalog = store.state.sessionContextCatalogLoaded
        }

        assertEquals(listOf(listed.id), reads.value)
        assertEquals(1, catalogReads.value)
        assertEquals(emptySet<String>(), store.state.sessionContextReads)
        val stats = store.state.sessionContextStats.getValue(listed.id)
        assertEquals(date(100), stats.updatedAt)
        assertEquals(62_000, stats.tokens)
        assertEquals(200_000, stats.contextLimit)
        assertEquals(42.4, stats.tokensPerSecond!!, 0.0001)
        assertEquals(ref, stats.model)
        assertEquals(listOf(model), store.state.sessionContextModels)
        assertEquals(
            ModelDisplayNames(listOf(model)),
            h.shared(ModelDisplayNames.modelDisplayNamesByServer)[server.persistenceID],
        )
        val restored = h.state { HomeFeature.State(server, snapshot(listOf(listed))) }
        assertEquals(stats, restored.sessionContextStats[listed.id])
    }

    @Test
    fun closingTheDrawerCancelsAndClearsInFlightReads() = homeTest { h ->
        val listed = session("ses_1", updatedAt = date(100), model = ref)
        val started = CompletableDeferred<Unit>()
        val cancelled = LockIsolated(false)
        val state = h.state {
            HomeFeature.State(server, snapshot(listOf(listed))).copy(
                sessionContextCatalogLoaded = true,
                sessionContextModels = listOf(model),
            )
        }
        val store = h.store(state) {
            this[OpenCodeClient] = client {
                copy(
                    transcript = { _, _, _ -> emptyList() },
                    contextUsage = { _, _ ->
                        started.complete(Unit)
                        try {
                            awaitCancellation()
                        } catch (cancellation: CancellationException) {
                            cancelled.setValue(true)
                            throw cancellation
                        }
                    },
                )
            }
        }
        store.exhaustive = false
        store.send(Action.SessionDrawerArrived(isOpen = true))
        assertTrue(eventually { started.isCompleted && store.state.sessionContextReads == setOf(listed.id) })
        store.send(Action.SessionDrawerArrived(isOpen = false))
        assertEquals(emptySet<String>(), store.state.sessionContextReads)
        assertTrue(eventually { cancelled.value })
        store.skipInFlightEffects()
    }

    @Test
    fun emptyClearsTheCacheUnlessADifferentNewerReadIsKept() = homeTest { h ->
        val listed = session("ses_1", updatedAt = date(100), model = ref)
        val cached = SessionContextStats(date(20), tokens = 62_000, contextLimit = 200_000, tokensPerSecond = 42.4, model = ref)
        val base = h.state {
            HomeFeature.State(server, snapshot(listOf(listed))).copy(
                sessionContextStats = mapOf(listed.id to cached),
                sessionContextReads = setOf(listed.id),
                sessionContextCatalogLoaded = true,
            )
        }
        val older = h.state {
            HomeFeature().reduce(
                base,
                Action.SessionContextStatsFetched(server.persistenceID, listed.id, date(10), OpenCodeContextReading.Empty),
            ).state
        }
        assertEquals(cached, older.sessionContextStats[listed.id])
        assertEquals(emptySet<String>(), older.sessionContextReads)

        val current = h.state {
            HomeFeature().reduce(
                base,
                Action.SessionContextStatsFetched(server.persistenceID, listed.id, date(20), OpenCodeContextReading.Empty),
            ).state
        }
        assertNull(current.sessionContextStats[listed.id])
        assertEquals(emptySet<String>(), current.sessionContextReads)
        assertTrue(h.state { SessionContextStatsStore.load(server.persistenceID) }.isEmpty())
    }

    @Test
    fun olderMeasuredIsIgnoredAndInconclusiveKeepsWhatIsShown() = homeTest { h ->
        val listed = session("ses_1", updatedAt = date(100), model = ref)
        val cached = SessionContextStats(date(20), tokens = 62_000, contextLimit = 200_000, tokensPerSecond = 42.4, model = ref)
        val base = h.state {
            HomeFeature.State(server, snapshot(listOf(listed))).copy(
                sessionContextStats = mapOf(listed.id to cached),
                sessionContextReads = setOf(listed.id),
                sessionContextCatalogLoaded = true,
            )
        }
        val older = h.state {
            HomeFeature().reduce(
                base,
                Action.SessionContextStatsFetched(
                    server.persistenceID,
                    listed.id,
                    date(10),
                    OpenCodeContextReading.Measured(OpenCodeContextUsage(5_000, ref, 99.0)),
                ),
            ).state
        }
        assertEquals(cached, older.sessionContextStats[listed.id])

        val inconclusive = h.state {
            HomeFeature().reduce(
                base,
                Action.SessionContextStatsFetched(server.persistenceID, listed.id, date(20), OpenCodeContextReading.Inconclusive),
            ).state
        }
        assertEquals(cached, inconclusive.sessionContextStats[listed.id])
        assertEquals(emptySet<String>(), inconclusive.sessionContextReads)
    }

    @Test
    fun catalogFillsMissingLimitsRemembersNamesAndPersistsThem() = homeTest { h ->
        val listed = session("ses_1", updatedAt = date(100), model = ref)
        val cached = SessionContextStats(date(20), tokens = 62_000, contextLimit = null, tokensPerSecond = 42.4, model = ref)
        val base = h.state {
            HomeFeature.State(server, snapshot(listOf(listed))).copy(sessionContextStats = mapOf(listed.id to cached))
        }
        val reduced = h.state {
            HomeFeature().reduce(base, Action.SessionContextCatalogLoaded(server.persistenceID, listOf(model)))
        }
        assertTrue(reduced.effect is ai.opencode.core.store.Effect.None)
        assertEquals(listOf(model), reduced.state.sessionContextModels)
        assertTrue(reduced.state.sessionContextCatalogLoaded)
        assertEquals(200_000, reduced.state.sessionContextStats.getValue(listed.id).contextLimit)
        assertEquals(
            ModelDisplayNames(listOf(model)),
            h.shared(ModelDisplayNames.modelDisplayNamesByServer)[server.persistenceID],
        )
        val restored = h.state { HomeFeature.State(server, snapshot(listOf(listed))) }
        assertEquals(200_000, restored.sessionContextStats[listed.id]?.contextLimit)
    }

    @Test
    fun staleServerResponsesAreIgnored() = homeTest { h ->
        val listed = session("ses_1", updatedAt = date(100), model = ref)
        val base = h.state {
            HomeFeature.State(server, snapshot(listOf(listed))).copy(sessionContextReads = setOf(listed.id))
        }
        val stale = h.state {
            HomeFeature().reduce(
                base,
                Action.SessionContextStatsFetched(
                    "other-server",
                    listed.id,
                    date(100),
                    OpenCodeContextReading.Measured(OpenCodeContextUsage(1_000, ref, 1.0)),
                ),
            ).state
        }
        assertEquals(base, stale)
        val wrongSession = h.state {
            HomeFeature().reduce(
                base,
                Action.SessionContextStatsFetched(
                    server.persistenceID,
                    "other",
                    date(100),
                    OpenCodeContextReading.Measured(OpenCodeContextUsage(1_000, ref, 1.0)),
                ),
            ).state
        }
        assertEquals(base, wrongSession)
        val staleCatalog = h.state {
            HomeFeature().reduce(base, Action.SessionContextCatalogLoaded("other-server", listOf(model))).state
        }
        assertEquals(base, staleCatalog)
    }
}
