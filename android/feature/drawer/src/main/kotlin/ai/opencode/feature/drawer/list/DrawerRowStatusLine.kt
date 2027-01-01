package ai.opencode.feature.drawer.list

import ai.opencode.core.ui.OpenCodeTheme
import ai.opencode.feature.drawer.DrawerRowStatus
import ai.opencode.feature.drawer.R
import ai.opencode.feature.session.ComposerStatusText
import ai.opencode.feature.session.header.SessionContextRing
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/** Fork: a drawer row's third line: `Model · Effort` beside `42 tok/s · 31% ctx`. */
@Composable
internal fun DrawerRowStatusLine(
    status: DrawerRowStatus,
    style: TextStyle,
    digitsStyle: TextStyle,
) {
    val colors = OpenCodeTheme.colors
    val tokensPerSecond = status.tokensPerSecond
    val speed = if (tokensPerSecond != null) ComposerStatusText.speedLabel(tokensPerSecond) else null
    val fraction = status.contextFraction
    val contextText = if (fraction != null) {
        stringResource(R.string.drawer_row_context_usage, SessionContextRing.percent(fraction))
    } else {
        null
    }
    val metrics = if (speed != null || contextText != null) {
        buildAnnotatedString {
            if (speed != null) {
                append(speed)
                if (contextText != null) append(ComposerStatusText.SEPARATOR)
            }
            if (contextText != null) {
                withStyle(SpanStyle(color = colors.secondaryText)) { append(contextText) }
            }
        }
    } else {
        null
    }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = listOfNotNull(status.model, status.effort).joinToString(ComposerStatusText.SEPARATOR),
            style = style,
            color = colors.tertiaryText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (metrics != null) {
            Text(
                text = metrics,
                style = digitsStyle,
                color = colors.tertiaryText,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
