package ai.opencode.feature.session

import ai.opencode.core.testing.TestIsolationRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import java.util.Locale

/** Fork: the composer's model/variant/speed caption and its formatting. */
class ComposerStatusTests {
    @get:Rule val isolation = TestIsolationRule()

    @Test
    fun lineShowsModelVariantAndSpeed() {
        assertEquals("Opus 5.5 · High · 42 tok/s", ComposerStatusText.line("Opus 5.5", "High", 42.4, Locale.US))
        assertEquals("Opus 5.5 · 42 tok/s", ComposerStatusText.line("Opus 5.5", null, 42.4, Locale.US))
        assertEquals("Opus 5.5 · High", ComposerStatusText.line("Opus 5.5", "High", null, Locale.US))
        assertEquals("Opus 5.5", ComposerStatusText.line("Opus 5.5", null, 0.0, Locale.US))
        assertNull(ComposerStatusText.line(" ", "High", 42.4, Locale.US))
    }

    @Test
    fun speedUsesOneDecimalBelowTen() {
        assertEquals("42", ComposerStatusText.speed(42.4, Locale.US))
        assertEquals("8.5", ComposerStatusText.speed(8.46, Locale.US))
        assertEquals("0.4", ComposerStatusText.speed(0.42, Locale.US))
    }
}
