package com.github.devapro.pttdroid.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import org.jetbrains.compose.resources.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.github.devapro.pttdroid.data.settings.AppSettings
import com.github.devapro.pttdroid.shared.resources.*
import org.jetbrains.compose.resources.DrawableResource
import com.github.devapro.pttdroid.ui.theme.PTTdroidTheme
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * Channel −/+ as a single pill.
 *
 * It used to be a full-width `SpaceEvenly` row, which threw − and + against opposite edges of
 * the phone: two targets a thumb cannot reach without regripping. Keep them grouped,
 * and size the whole pill from the widest enabled channel label, not the current selection.
 * The weighted text cell respects narrow-window constraints without moving either button.
 *
 * Bounds are enforced here as well as in the reducer so the ends visibly disable rather than
 * silently doing nothing.
 */
@Composable
fun ChannelSelector(
    channel: Int,
    enabled: Boolean,
    onChannelChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    channelName: String = "",
    availableChannels: List<Int>? = null,
    channelNames: Map<Int, String> = emptyMap(),
    occupiedChannels: Map<Int, List<String>> = emptyMap(),
) {
    var expanded by remember { mutableStateOf(false) }
    val range = availableChannels?.sorted() ?: AppSettings.CHANNEL_RANGE.toList()
    val previous = range.lastOrNull { it < channel }
    val next = range.firstOrNull { it > channel }
    val namedStyle = MaterialTheme.typography.titleLarge
    val numberStyle = MaterialTheme.typography.displayMedium
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // Measure both named and unnamed channels with the actual typography/font scale.
    // Include the current label as a fallback for previews and a channel just disabled
    // by the administrator. The catalog is stable when selecting a different active channel.
    val labels = remember(range, channelNames, channel, channelName) {
        (range + channel).distinct().map { id ->
            val name = if (id == channel) channelName else channelNames[id].orEmpty()
            channelLabel(id, name) to name.isNotBlank()
        }
    }
    val textWidth = remember(labels, namedStyle, numberStyle, measurer, density) {
        val widest = labels.maxOfOrNull { (label, named) ->
            measurer.measure(
                AnnotatedString(label),
                style = if (named) namedStyle else numberStyle,
                softWrap = false,
                maxLines = 1,
            ).size.width
        } ?: 0
        maxOf(64.dp, with(density) { widest.toDp() } + 2.dp)
    }
    // Two 52 dp buttons, two 4 dp gaps, and 8 dp padding at each edge.
    val selectorWidth = textWidth + 128.dp

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(Res.string.channel_label).uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Surface(
            modifier = Modifier.padding(top = 6.dp).width(selectorWidth).alpha(if (enabled) 1f else 0.45f),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                StepButton(
                    icon = Res.drawable.ic_minus,
                    description = Res.string.cd_channel_down,
                    enabled = enabled && previous != null,
                    onClick = { previous?.let(onChannelChange) },
                )
                Box(Modifier.weight(1f)) {
                Text(
                    text = channelLabel(channel, channelName),
                    modifier = Modifier.clickable(enabled = enabled) { expanded = true }.padding(vertical = 4.dp).align(Alignment.Center),
                    textAlign = TextAlign.Center,
                    style = if (channelName.isBlank()) numberStyle else namedStyle,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (expanded && enabled) {
                val gap = with(density) { 8.dp.roundToPx() }
                val position = remember(gap) {
                    object : PopupPositionProvider {
                        override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
                            val x = (anchorBounds.left + (anchorBounds.width - popupContentSize.width) / 2)
                                .coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
                            return IntOffset(x, (anchorBounds.top - popupContentSize.height - gap).coerceAtLeast(0))
                        }
                    }
                }
                Popup(popupPositionProvider = position, onDismissRequest = { expanded = false }, properties = PopupProperties(focusable = true)) {
                    Surface(shape = MaterialTheme.shapes.medium, tonalElevation = 6.dp, shadowElevation = 8.dp) {
                    Column(Modifier.widthIn(min = 200.dp, max = 320.dp).heightIn(max = 280.dp).verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
                    val choices = occupiedChannels.filterKeys { it in range || it == channel }.entries.sortedBy { it.key }
                    if (choices.isEmpty()) DropdownMenuItem(text = { Text(stringResource(Res.string.presence_empty)) }, onClick = {}, enabled = false)
                    choices.forEach { (id, names) ->
                        DropdownMenuItem(text = {
                            Column {
                                Text((if (id == channel) "✓ " else "") + channelLabel(id, channelNames[id].orEmpty()), color = if (id == channel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                                Text(if (names.isEmpty()) stringResource(Res.string.presence_hidden) else names.joinToString(", "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }, onClick = { expanded = false; if (id != channel) onChannelChange(id) })
                    }
                    }
                    }
                }
                }
                }
                StepButton(
                    icon = Res.drawable.ic_plus,
                    description = Res.string.cd_channel_up,
                    enabled = enabled && next != null,
                    onClick = { next?.let(onChannelChange) },
                )
            }
        }
    }
}

private fun channelLabel(id: Int, name: String): String =
    id.toString().padStart(2, '0') + if (name.isBlank()) "" else " – " + name

@Composable
private fun StepButton(
    icon: DrawableResource,
    description: StringResource,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    FilledTonalIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(52.dp),
        colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = stringResource(description),
            modifier = Modifier.size(26.dp),
        )
    }
}

@Preview
@Composable
private fun ChannelSelectorPreview() {
    PTTdroidTheme {
        ChannelSelector(channel = 3, enabled = true, onChannelChange = {})
    }
}

@Preview(widthDp = 440)
@Composable
private fun ChannelSelectorNamedPreview() {
    PTTdroidTheme {
        ChannelSelector(
            channel = 3,
            channelName = "Luca",
            availableChannels = listOf(1, 3, 4),
            channelNames = mapOf(1 to "Famiglia", 3 to "Luca", 4 to "Comunicazioni"),
            enabled = true,
            onChannelChange = {},
        )
    }
}

@Preview
@Composable
private fun ChannelSelectorLockedPreview() {
    PTTdroidTheme {
        ChannelSelector(channel = 99, enabled = false, onChannelChange = {})
    }
}
