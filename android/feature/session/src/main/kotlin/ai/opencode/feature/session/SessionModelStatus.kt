package ai.opencode.feature.session

import ai.opencode.core.ui.OpenCodeTextStyles
import ai.opencode.core.ui.OpenCodeTheme
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow

/**
 * Fork: the model in use, its reasoning variant and the last finished reply's output speed, as a
 * right-aligned 12 sp caption above the composer card on the card's trailing edge.
 */
@Composable
internal fun ComposerModelStatusLine(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = OpenCodeTextStyles.caption1.copy(fontWeight = FontWeight.Medium),
        color = OpenCodeTheme.colors.secondaryText,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.End,
        modifier = modifier
            .fillMaxWidth()
            .testTag("composer-model-status"),
    )
}
