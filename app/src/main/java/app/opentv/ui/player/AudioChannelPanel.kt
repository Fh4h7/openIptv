/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.opentv.R
import app.opentv.data.model.AudioChannel
import app.opentv.player.AudioChannelEngine
import java.util.Locale

private val PanelBg = Color(0xE6101018)
private val Accent = Color(0xFFE5243B)

/**
 * Compact audio-channel bar that sits at the bottom of the player: delay readout and buffer bar
 * with the shift buttons on the left, the channel list on the right. It is deliberately short so
 * the scoreboard and clock at the top of the picture stay visible.
 */
@Composable
fun AudioChannelPanel(
    channels: List<AudioChannel>,
    state: AudioChannelEngine.State,
    onSelect: (AudioChannel) -> Unit,
    onStop: () -> Unit,
    onShift: (Long) -> Unit,
    onLive: () -> Unit,
    onClose: () -> Unit,
    firstFocus: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val maxSeconds = 120
    val canShift = state.active && state.bufferedSeconds > 0

    Row(
        modifier
            .widthIn(max = 560.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(PanelBg)
            .padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // ---- Left: delay, buffer, shift buttons ----
        Column(Modifier.width(250.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text(
                        String.format(Locale.US, "%.1f s", state.behindMillis / 1000f),
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (state.behindMillis > 0) Accent else Color.White,
                    )
                    Text(
                        stringResource(R.string.player_audio_channels),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.6f),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MiniButton(
                        label = stringResource(R.string.player_audio_ts_live),
                        enabled = state.behindMillis > 0,
                        onClick = onLive,
                    )
                    MiniButton(label = "\u2715", onClick = onClose)
                }
            }

            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { (state.bufferedSeconds.toFloat() / maxSeconds).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                color = Accent,
                trackColor = Color.White.copy(alpha = 0.18f),
            )
            Spacer(Modifier.height(3.dp))
            Text(
                stringResource(R.string.player_audio_ts_ram, state.bufferedSeconds, maxSeconds),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.6f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                listOf(
                    "\u22125" to -5000L,
                    "\u22121" to -1000L,
                    "\u2212\u00BD" to -500L,
                    "+\u00BD" to 500L,
                    "+1" to 1000L,
                    "+5" to 5000L,
                ).forEach { (label, delta) ->
                    MiniButton(
                        label = label,
                        enabled = canShift,
                        onClick = { onShift(delta) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            if (state.error != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    state.error,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // ---- Right: channel list ----
        Column(
            Modifier.weight(1f).heightIn(max = 118.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            if (channels.isEmpty()) {
                Text(
                    stringResource(R.string.player_audio_channels_empty),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.6f),
                    modifier = Modifier.padding(6.dp),
                )
            }
            ListRow(
                label = stringResource(R.string.player_audio_channel_off),
                selected = !state.active,
                focusRequester = firstFocus,
                onClick = onStop,
            )
            channels.forEach { channel ->
                ListRow(
                    label = channel.name,
                    selected = state.channel?.url == channel.url,
                    focusRequester = null,
                    onClick = { onSelect(channel) },
                )
            }
        }
    }
}

@Composable
private fun ListRow(
    label: String,
    selected: Boolean,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val background = when {
        selected -> Accent
        focused -> Color.White.copy(alpha = 0.28f)
        else -> Color.White.copy(alpha = 0.08f)
    }
    Box(
        Modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(8.dp))
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Normal,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun MiniButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    var focused by remember { mutableStateOf(false) }
    val background = when {
        !enabled -> Color.White.copy(alpha = 0.05f)
        focused -> Accent
        else -> Color.White.copy(alpha = 0.14f)
    }
    Box(
        modifier
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(8.dp))
            .background(background)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            color = if (enabled) Color.White else Color.White.copy(alpha = 0.3f),
        )
    }
}
