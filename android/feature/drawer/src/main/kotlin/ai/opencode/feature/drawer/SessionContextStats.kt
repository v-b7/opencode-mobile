package ai.opencode.feature.drawer

import ai.opencode.core.sharing.FileDirectory
import ai.opencode.core.sharing.InstantSerializer
import ai.opencode.core.sharing.SharedKey
import ai.opencode.core.sharing.shared
import ai.opencode.server.model.OpenCodeModelRef
import java.time.Instant
import kotlinx.serialization.Serializable

/*
 * Fork: the context window usage, output speed and model a drawer row last learned for a session,
 * kept per server in Documents so rows show their numbers right after a relaunch (until the
 * session changes and the next read lands).
 */

/** What one context read found for a session at [updatedAt] (the session's stamp when it began). */
@Serializable
data class SessionContextStats(
    @Serializable(with = InstantSerializer::class) val updatedAt: Instant,
    val tokens: Int,
    val contextLimit: Int? = null,
    val tokensPerSecond: Double? = null,
    val model: OpenCodeModelRef,
)

/** One session's saved stats, keyed by its ID in [StoredSessionContexts]. */
@Serializable
data class StoredSessionContext(val sessionID: String, val stats: SessionContextStats)

/** The bounded per-server entries of `session-context-stats.json`. */
@Serializable
data class StoredSessionContexts(val entries: List<StoredSessionContext> = emptyList())

/** Reads and writes `session-context-stats.json`, keeping the newest entries per server. */
object SessionContextStatsStore {
    private const val LIMIT = 64

    private val key = SharedKey.fileStorage<Map<String, StoredSessionContexts>>(
        FileDirectory.Documents,
        "session-context-stats.json",
        emptyMap(),
    )

    fun load(serverID: String): Map<String, SessionContextStats> {
        val stored = shared(key).value[serverID] ?: return emptyMap()
        if (stored.entries.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, SessionContextStats>(stored.entries.size)
        for (entry in stored.entries) result.putIfAbsent(entry.sessionID, entry.stats)
        return result
    }

    fun save(serverID: String, stats: Map<String, SessionContextStats>) {
        val entries = stats.entries
            .sortedWith(compareByDescending<Map.Entry<String, SessionContextStats>> { it.value.updatedAt }.thenBy { it.key })
            .take(LIMIT)
            .map { StoredSessionContext(it.key, it.value) }
        val reference = shared(key)
        val current = reference.value
        val updated = if (entries.isEmpty()) current - serverID else current + (serverID to StoredSessionContexts(entries))
        if (updated == current) return
        reference.set(updated)
    }

    fun remove(serverID: String, sessionID: String) {
        val reference = shared(key)
        val current = reference.value
        val serverEntries = current[serverID] ?: return
        if (serverEntries.entries.none { it.sessionID == sessionID }) return
        val remaining = serverEntries.entries.filterNot { it.sessionID == sessionID }
        val updated = if (remaining.isEmpty()) current - serverID else current + (serverID to StoredSessionContexts(remaining))
        reference.set(updated)
    }
}
