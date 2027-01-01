package ai.opencode.feature.drawer

import ai.opencode.feature.composer.modelpicker.ModelDisplayNames
import ai.opencode.server.model.ModelVariant
import ai.opencode.server.model.OpenCodeModel
import ai.opencode.server.model.OpenCodeModelRef
import ai.opencode.server.model.OpenCodeSession
import ai.opencode.server.model.model

/** Fork: the model, reasoning effort, speed and context share a drawer row's third line shows. */
data class DrawerRowStatus(
    val model: String,
    val effort: String? = null,
    val tokensPerSecond: Double? = null,
    val contextFraction: Double? = null,
)

/** A model's context window from the loaded catalog, a fallback limit, or another cached read of the same model. */
internal fun HomeFeature.State.knownContextLimit(ref: OpenCodeModelRef, fallback: Int? = null): Int? =
    sessionContextModels.model(ref)?.contextLimit
        ?: fallback
        ?: sessionContextStats.values.firstNotNullOfOrNull { stats -> if (stats.model.sameModel(ref)) stats.contextLimit else null }

/**
 * The row's third line for [session], or null when the session has no model to name. Live detail
 * context wins over a newer snapshot, then the persisted/read cache, then any snapshot fallback.
 */
internal fun HomeFeature.State.drawerRowStatus(
    session: OpenCodeSession,
    modelDisplayNames: ModelDisplayNames,
): DrawerRowStatus? {
    val ref = session.model ?: return null
    val detail = sessionDetail?.takeIf { it.session?.id == session.id }
    val snapshot = sessionSnapshots[session.id]
    val cached = sessionContextStats[session.id]
    val modelInfo = detail?.models?.model(ref) ?: snapshot?.models?.model(ref) ?: sessionContextModels.model(ref)
    val catalogModels = sessionContextModels.ifEmpty { snapshot?.models.orEmpty().ifEmpty { detail?.models.orEmpty() } }
    val displayName = modelInfo?.takeIf { ModelDisplayNames.usable(it.name, it.key, it.modelID) }?.name
        ?: modelDisplayNames.name(ref)
        ?: ModelDisplayNames(catalogModels).unambiguousName(ref)
        ?: modelDisplayNames.unambiguousName(ref)
        ?: ModelDisplayNames.prettify(ref.id)
    val shortName = OpenCodeModel(
        modelID = ref.id,
        providerID = ref.providerID,
        name = displayName,
        canonicalProviderID = modelInfo?.canonicalProviderID,
    ).shortName
    val effort = ref.variant?.takeIf { it.isNotEmpty() && it != "default" }?.let(ModelVariant::label)

    val live = detail?.contextUsage
    val snapshotContext = snapshot?.context
    val snapshotStamp = snapshot?.session?.updatedAt
    val snapshotWins = cached == null || (snapshotContext != null && snapshotStamp != null && snapshotStamp > cached.updatedAt)

    var tokens: Int? = null
    var limit: Int? = null
    var speed: Double? = null
    when {
        live != null -> {
            tokens = live.tokens
            limit = detail?.models?.model(live.model)?.contextLimit
                ?: knownContextLimit(live.model, fallback = cached?.takeIf { it.model.sameModel(live.model) }?.contextLimit)
            speed = live.tokensPerSecond
        }
        snapshotContext != null && snapshotWins -> {
            tokens = snapshotContext.tokens
            limit = snapshot?.models?.model(snapshotContext.model)?.contextLimit
                ?: knownContextLimit(snapshotContext.model, fallback = cached?.takeIf { it.model.sameModel(snapshotContext.model) }?.contextLimit)
            speed = snapshotContext.tokensPerSecond
        }
        cached != null -> {
            tokens = cached.tokens
            limit = knownContextLimit(cached.model, fallback = cached.contextLimit)
            speed = cached.tokensPerSecond
        }
    }
    val fraction = if (tokens != null && limit != null && limit > 0) tokens.toDouble() / limit.toDouble() else null
    return DrawerRowStatus(
        model = shortName,
        effort = effort,
        tokensPerSecond = speed?.takeIf { it > 0.0 && it.isFinite() },
        contextFraction = fraction,
    )
}
