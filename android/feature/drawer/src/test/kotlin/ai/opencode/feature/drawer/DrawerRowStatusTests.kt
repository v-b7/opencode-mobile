package ai.opencode.feature.drawer

import ai.opencode.core.testing.TestIsolationRule
import ai.opencode.feature.drawer.HomeFeatureTestSupport.date
import ai.opencode.feature.drawer.HomeFeatureTestSupport.homeTest
import ai.opencode.feature.drawer.HomeFeatureTestSupport.snapshot
import ai.opencode.feature.drawer.list.DrawerListInputs
import ai.opencode.feature.drawer.list.DrawerListModel
import ai.opencode.feature.drawer.list.DrawerRowDesign
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.model.OpenCodeContextUsage
import ai.opencode.server.model.OpenCodeModel
import ai.opencode.server.model.OpenCodeModelRef
import ai.opencode.server.model.OpenCodeSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** Fork: the model, effort, speed and context values a drawer row shows and reads to TalkBack. */
class DrawerRowStatusTests {
    @get:Rule val isolation = TestIsolationRule()

    private val server = OpenCodeServer(url = "http://localhost:9", username = "", password = "")
    private val ref = OpenCodeModelRef(id = "claude-opus-5-5", providerID = "anthropic", variant = "high")
    private val model = OpenCodeModel(
        modelID = "claude-opus-5-5",
        providerID = "anthropic",
        name = "Claude Opus 5.5",
        contextLimit = 100_000,
        variants = listOf("high"),
    )

    private fun session(id: String, model: OpenCodeModelRef? = ref, updatedAt: java.time.Instant = date(100)) =
        OpenCodeSession(
            id = id,
            serverTitle = id,
            projectID = "p",
            directory = "/p",
            updatedAt = updatedAt,
            idleMilliseconds = 1_000,
            viewedMilliseconds = 1_000,
            model = model,
        )

    private fun HomeFeatureTestSupport.Harness.rows(vararg sessions: OpenCodeSession, build: HomeFeature.State.() -> HomeFeature.State) =
        state {
            val base = HomeFeature.State(server, snapshot(sessions.toList())).build()
            DrawerListModel.build(
                state = base,
                inputs = DrawerListInputs(selectedSessionID = null, reducedMotion = false, increasedContrast = false),
                liftedID = null,
                now = date(100),
                timestamp = { _, _ -> "" },
                project = { _, _ -> null },
            ).rows
        }

    @Test
    fun rowShowsModelEffortSpeedAndContextAndSpeaksItToTalkBack() = homeTest { h ->
        val session = session("ses_1")
        val cached = SessionContextStats(
            updatedAt = date(100),
            tokens = 62_000,
            contextLimit = 200_000,
            tokensPerSecond = 42.4,
            model = ref,
        )
        val rows = h.rows(session) {
            copy(sessionContextModels = listOf(model.copy(contextLimit = 200_000)), sessionContextStats = mapOf(session.id to cached))
        }
        val row = rows.getValue(session.id)
        val status = row.status!!
        assertEquals("Opus 5.5", status.model)
        assertEquals("High", status.effort)
        assertEquals(42.4, status.tokensPerSecond!!, 0.0001)
        assertEquals(0.31, status.contextFraction!!, 0.000001)
        assertEquals("Opus 5.5, High, 42 tokens per second, 31% context used", h.state { row.accessibilityValue })
    }

    @Test
    fun sessionsWithoutAModelOmitTheLineAndUnknownMetricsHideIndependently() = homeTest { h ->
        val noModel = session("no_model", model = null)
        val speedOnly = session("speed_only", model = ref.copy(variant = null))
        val rows = h.rows(noModel, speedOnly) {
            copy(
                sessionContextStats = mapOf(
                    speedOnly.id to SessionContextStats(
                        updatedAt = date(100),
                        tokens = 500,
                        contextLimit = null,
                        tokensPerSecond = 8.46,
                        model = ref.copy(variant = null),
                    ),
                ),
            )
        }
        assertNull(rows.getValue(noModel.id).status)
        assertEquals(
            DrawerRowStatus(model = "Opus 5.5", effort = null, tokensPerSecond = 8.46, contextFraction = null),
            rows.getValue(speedOnly.id).status,
        )
        assertEquals(
            "Opus 5.5, 8.5 tokens per second",
            h.state { rows.getValue(speedOnly.id).accessibilityValue },
        )
        // A model is named even before any stats arrive, and the line still shows.
        val emptyRows = h.rows(session("fresh"), session("fresh2", model = ref.copy(variant = "default"))) { this }
        assertEquals(DrawerRowStatus(model = "Opus 5.5", effort = "High"), emptyRows.getValue("fresh").status)
        assertEquals(DrawerRowStatus(model = "Opus 5.5"), emptyRows.getValue("fresh2").status)
    }

    @Test
    fun liveThenNewerSnapshotThenCachedStatsDecideTheShownNumbers() = homeTest { h ->
        val session = session("ses_1")
        val cached = SessionContextStats(
            updatedAt = date(50),
            tokens = 10_000,
            contextLimit = 100_000,
            tokensPerSecond = 5.0,
            model = ref,
        )
        val snapshotContext = OpenCodeContextUsage(tokens = 80_000, model = ref, tokensPerSecond = 7.0)
        val snapshot = h.state {
            val opened = HomeFeature.State(server, snapshot(listOf(session))).openingDetail(session, cachedItems = emptyList())
            val detail = opened.sessionDetail!!.copy(contextUsage = snapshotContext, models = listOf(model))
            opened.copy(sessionDetail = detail).rememberingSession().sessionSnapshots.getValue(session.id)
        }
        val olderSnapshot = snapshot.copy(session = snapshot.session.copy(updatedAt = date(40)))

        val newerRows = h.rows(session) {
            copy(sessionContextStats = mapOf(session.id to cached), sessionSnapshots = mapOf(session.id to snapshot))
        }
        assertEquals(DrawerRowStatus("Opus 5.5", "High", tokensPerSecond = 7.0, contextFraction = 0.8), newerRows.getValue(session.id).status)

        val olderRows = h.rows(session) {
            copy(sessionContextStats = mapOf(session.id to cached), sessionSnapshots = mapOf(session.id to olderSnapshot))
        }
        assertEquals(DrawerRowStatus("Opus 5.5", "High", tokensPerSecond = 5.0, contextFraction = 0.1), olderRows.getValue(session.id).status)

        val liveUsage = OpenCodeContextUsage(tokens = 30_000, model = ref, tokensPerSecond = 9.0)
        val liveState = h.state {
            val opened = HomeFeature.State(server, snapshot(listOf(session)))
                .copy(sessionContextStats = mapOf(session.id to cached), sessionSnapshots = mapOf(session.id to snapshot))
                .openingDetail(session, cachedItems = emptyList())
            opened.copy(sessionDetail = opened.sessionDetail!!.copy(contextUsage = liveUsage, models = listOf(model)))
        }
        val liveStatus = h.state { liveState.drawerRowStatus(session, ai.opencode.feature.composer.modelpicker.ModelDisplayNames()) }
        assertEquals(DrawerRowStatus("Opus 5.5", "High", tokensPerSecond = 9.0, contextFraction = 0.3), liveStatus)
    }

    @Test
    fun designRemainsTwoLineButTheRowGrowsForItsThirdLine() = homeTest { h ->
        // The row's status line is drawn for both flat and two-line designs; only its presence adds padding.
        val rows = h.rows(session("with_model"), session("without_model", model = null)) {
            copy(sessionContextModels = listOf(model))
        }
        assertEquals(DrawerRowDesign(showTime = false, showProject = false, twoLine = false, showTile = true), rows.getValue("with_model").design)
        assertEquals(DrawerRowDesign(showTime = false, showProject = false, twoLine = false, showTile = true), rows.getValue("without_model").design)
        assertEquals("Opus 5.5", rows.getValue("with_model").status?.model)
        assertNull(rows.getValue("without_model").status)
    }
}
