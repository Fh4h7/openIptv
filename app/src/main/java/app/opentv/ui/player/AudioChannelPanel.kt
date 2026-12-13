/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.opentv.R
import app.opentv.data.model.AudioChannel
import app.opentv.player.AudioChannelEngine

/**
 * The audio-channel drawer in the player: pick a station, step back through the last two minutes,
 * and see at a glance how much of it is actually in memory.
 *
 * Everything is reachable with a d-pad: the list, the timeshift buttons and the live button are all
 * ordinary focusable rows, so the remote's arrows walk through them and OK picks one.
 */
@Composable
fun AudioChannelPanel(
    channels: List<AudioChannel>,
    state: AudioChannelEngine.State,
    onSelect: (AudioChannel) -> Unit,
    onStop: () -> Unit,
    onBack: (Int) -> Unit,
    onLive: () -> Unit,
    firstFocus: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val maxSeconds = 120

    Column(
        modifier
            .widthIn(max = 460.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color.Black.copy(alpha = 0.92f))
            .padding(16.dp),
    ) {
        Text(
            stringResource(R.string.player_audio_channels),
            style = MaterialTheme.typography.titleMedium,
            color = Color.White.copy(alpha = 0.7f),
        )
        Spacer(Modifier.height(8.dp))

        if (channels.isEmpty()) {
            Text(
                stringResource(R.string.player_audio_channels_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.6f),
                modifier = Modifier.padding(8.dp),
            )
        } else {
            Column(
                Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PanelRow(
                    label = stringResource(R.string.player_audio_channel_off),
                    selected = !state.active,
                    focusRequester = firstFocus,
                    onClick = onStop,
                )
                channels.forEach { channel ->
                    PanelRow(
                        label = channel.name,
                        detail = channel.group,
                        selected = state.channel?.url == channel.url,
                        focusRequester = null,
                        onClick = { onSelect(channel) },
                    )
                }
            }
        }

        if (state.active) {
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = Color.White.copy(alpha = 0.15f))
            Spacer(Modifier.height(12.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(10, 30, 60).forEach { seconds ->
                    PanelAction(
                        label = stringResource(R.string.player_audio_ts_back, seconds),
                        enabled = state.bufferedSeconds > 0,
                        onClick = { onBack(seconds) },
                    )
                }
                PanelAction(
                    label = stringResource(R.string.player_audio_ts_live),
                    selected = state.behindSeconds == 0,
                    enabled = state.behindSeconds > 0,
                    onClick = onLive,
                )
            }

            Spacer(Modifier.height(12.dp))

            LinearProgressIndicator(
                progress = { (state.bufferedSeconds.toFloat() / maxSeconds.toFloat()).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                color = MaterialTheme.colorScheme.primary,
                trackColor = Color.White.copy(alpha = 0.2f),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.player_audio_ts_ram, state.bufferedSeconds, maxSeconds),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.7f),
            )
            Text(
                if (state.behindSeconds > 0) {
                    stringResource(R.string.player_audio_ts_behind, state.behindSeconds)
                } else {
                    stringResource(R.string.player_audio_ts_live_now)
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (state.behindSeconds > 0) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.7f),
            )
            if (state.error != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    state.error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun PanelRow(
    label: String,
    selected: Boolean,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
    detail: String? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val background = when {
        focused -> MaterialTheme.colorScheme.primary
        selected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
        else -> Color.Transparent
    }
    val foreground = if (focused) MaterialTheme.colorScheme.onPrimary else Color.White
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(8.dp))
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!detail.isNullOrBlank()) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = foreground.copy(alpha = 0.65f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            Spacer(Modifier.width(8.dp))
            Text("●", color = foreground, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun PanelAction(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    selected: Boolean = false,
) {
    var focused by remember { mutableStateOf(false) }
    val background = when {
        !enabled -> Color.White.copy(alpha = 0.06f)
        focused -> MaterialTheme.colorScheme.primary
        selected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
        else -> Color.White.copy(alpha = 0.14f)
    }
    val foreground = when {
        !enabled -> Color.White.copy(alpha = 0.35f)
        focused -> MaterialTheme.colorScheme.onPrimary
        else -> Color.White
    }
    Box(
        Modifier
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(10.dp))
            .background(background)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier.border(0.dp, Color.Transparent))
            .padding(horizontal = 14.dp, vertical = 9.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = foreground)
    }
}
