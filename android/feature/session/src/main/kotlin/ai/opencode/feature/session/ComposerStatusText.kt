package ai.opencode.feature.session

import ai.opencode.core.strings.localized
import ai.opencode.core.ui.appFormattingLocale
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Fork: the caption above the composer ("Opus 5.5 · High · 42 tok/s"). The variant is omitted at
 * the model's default level and the speed when no finished reply's timing is known.
 */
object ComposerStatusText {
    const val SEPARATOR = " · "

    fun line(
        model: String,
        variant: String?,
        tokensPerSecond: Double?,
        locale: Locale = appFormattingLocale(),
    ): String? {
        val name = model.trim()
        if (name.isEmpty()) return null
        return buildList {
            add(name)
            variant?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
            tokensPerSecond?.takeIf { it > 0.0 && it.isFinite() }?.let { add(speedLabel(it, locale)) }
        }.joinToString(SEPARATOR)
    }

    /** "42 tok/s" for one speed value. */
    fun speedLabel(tokensPerSecond: Double, locale: Locale = appFormattingLocale()): String =
        localized(R.string.session_model_status_speed, speed(tokensPerSecond, locale))

    /** Output tokens per second: whole numbers from 10, one decimal below so a slow reply never reads 0. */
    fun speed(tokensPerSecond: Double, locale: Locale = appFormattingLocale()): String {
        if (tokensPerSecond >= 10.0) return NumberFormat.getIntegerInstance(locale).format(tokensPerSecond.roundToLong())
        val format = NumberFormat.getNumberInstance(locale).apply {
            minimumFractionDigits = 1
            maximumFractionDigits = 1
        }
        return format.format(tokensPerSecond)
    }
}
