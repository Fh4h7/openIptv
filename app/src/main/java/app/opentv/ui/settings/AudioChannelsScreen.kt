/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.settings

import android.app.Application
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.opentv.R
import app.opentv.core.ServiceLocator
import app.opentv.data.model.AudioChannel
import app.opentv.data.model.AudioPlaylist
import app.opentv.ui.RemoteTextField
import app.opentv.ui.ScreenHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AudioChannelsViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = ServiceLocator.get(app)

    val channels: StateFlow<List<AudioChannel>> = graph.settings.audioChannels

    sealed interface Status {
        data object Idle : Status
        data object Reading : Status
        data class Added(val name: String) : Status
        data object Duplicate : Status
        data class Imported(val count: Int) : Status
        data object ImportFailed : Status
    }

    private val _status = MutableStateFlow<Status>(Status.Idle)
    val status: StateFlow<Status> = _status.asStateFlow()

    fun clearStatus() {
        _status.value = Status.Idle
    }

    /** Store a hand-typed channel. A bare playlist address is imported instead. */
    fun add(name: String, rawUrl: String) {
        val url = rawUrl.trim()
        if (url.isBlank()) return
        if (AudioPlaylist.looksLikePlaylist(url)) {
            importFromLink(url)
            return
        }
        val label = name.trim().ifBlank { hostOf(url) }
        if (graph.settings.audioChannels.value.any { it.url.equals(url, ignoreCase = true) }) {
            _status.value = Status.Duplicate
            return
        }
        graph.settings.addAudioChannel(AudioChannel(name = label, url = url))
        _status.value = Status.Added(label)
    }

    /** Pull a playlist over the network and add every audio entry in it. */
    fun importFromLink(rawUrl: String) {
        val url = rawUrl.trim()
        if (url.isBlank()) return
        viewModelScope.launch {
            _status.value = Status.Reading
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    val request = okhttp3.Request.Builder().url(url).build()
                    graph.httpClient.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) error("HTTP ${response.code}")
                        response.body?.string().orEmpty()
                    }
                }.getOrNull()
            }
            _status.value = ingest(text)
        }
    }

    /** Read a playlist the user picked from storage and add every audio entry in it. */
    fun importFile(uri: Uri) {
        viewModelScope.launch {
            _status.value = Status.Reading
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    getApplication<Application>().contentResolver.openInputStream(uri)
                        ?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
            }
            _status.value = ingest(text)
        }
    }

    fun remove(channel: AudioChannel) = graph.settings.removeAudioChannel(channel.url)

    private fun ingest(text: String?): Status {
        if (text.isNullOrBlank()) return Status.ImportFailed
        val parsed = AudioPlaylist.parse(text)
        if (parsed.isEmpty()) return Status.ImportFailed
        val before = graph.settings.audioChannels.value.size
        graph.settings.addAudioChannels(parsed)
        val added = graph.settings.audioChannels.value.size - before
        return if (added <= 0) Status.Duplicate else Status.Imported(added)
    }
}

/**
 * Manage the audio-only streams played alongside a channel.
 *
 * The list lives on this device only — it is not catalogue data from a provider, so it is kept
 * with the other preferences rather than in the database, and adding or removing one takes effect
 * the next time the audio drawer in the player is opened.
 */
@Composable
fun AudioChannelsScreen(onBack: () -> Unit) {
    val viewModel: AudioChannelsViewModel = viewModel()
    val channels by viewModel.channels.collectAsState()
    val status by viewModel.status.collectAsState()
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importFile(uri)
    }

    // Clear the fields once an entry sticks, so the next one starts empty.
    LaunchedEffect(status) {
        if (status is AudioChannelsViewModel.Status.Added) {
            name = ""
            url = ""
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp, vertical = 24.dp),
    ) {
        ScreenHeader(stringResource(R.string.settings_audio_channels_title)) {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.common_done)) }
        }

        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.audio_channels_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(max = 760.dp),
        )

        Spacer(Modifier.height(16.dp))

        RemoteTextField(
            value = name,
            onValueChange = {
                name = it
                if (status !is AudioChannelsViewModel.Status.Idle) viewModel.clearStatus()
            },
            label = { Text(stringResource(R.string.audio_channels_name)) },
            placeholder = { Text(stringResource(R.string.audio_channels_name_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp),
        )

        Spacer(Modifier.height(10.dp))

        RemoteTextField(
            value = url,
            onValueChange = {
                url = it
                if (status !is AudioChannelsViewModel.Status.Idle) viewModel.clearStatus()
            },
            label = { Text(stringResource(R.string.audio_channels_url)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp),
        )

        Spacer(Modifier.height(10.dp))

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = { viewModel.add(name, url) },
                enabled = url.isNotBlank() && status !is AudioChannelsViewModel.Status.Reading,
            ) { Text(stringResource(R.string.audio_channels_add)) }

            OutlinedButton(
                onClick = { picker.launch(arrayOf("*/*")) },
                enabled = status !is AudioChannelsViewModel.Status.Reading,
            ) { Text(stringResource(R.string.audio_channels_import_file)) }

            OutlinedButton(
                onClick = { viewModel.importFromLink(url) },
                enabled = url.isNotBlank() && status !is AudioChannelsViewModel.Status.Reading,
            ) { Text(stringResource(R.string.audio_channels_import_url)) }
        }

        Spacer(Modifier.height(10.dp))

        when (val s = status) {
            is AudioChannelsViewModel.Status.Reading -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.height(18.dp).width(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.audio_channels_reading), style = MaterialTheme.typography.bodyMedium)
            }
            is AudioChannelsViewModel.Status.Added -> Text(
                stringResource(R.string.audio_channels_added, s.name),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            is AudioChannelsViewModel.Status.Imported -> Text(
                stringResource(R.string.audio_channels_imported, s.count),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            is AudioChannelsViewModel.Status.Duplicate -> Text(
                stringResource(R.string.audio_channels_exists),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            is AudioChannelsViewModel.Status.ImportFailed -> Text(
                stringResource(R.string.audio_channels_import_failed),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
            AudioChannelsViewModel.Status.Idle -> Unit
        }

        Spacer(Modifier.height(18.dp))

        if (channels.isEmpty()) {
            Text(
                stringResource(R.string.audio_channels_empty),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.widthIn(max = 760.dp),
            ) {
                items(channels, key = { it.url }) { channel ->
                    AudioChannelRow(channel = channel, onRemove = { viewModel.remove(channel) })
                }
            }
        }
    }
}

@Composable
private fun AudioChannelRow(channel: AudioChannel, onRemove: () -> Unit) {
    Card {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    channel.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    hostOf(channel.url),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onRemove) { Text(stringResource(R.string.common_remove)) }
        }
    }
}

/** Host only: a stream URL can carry an account token, which has no place on a settings list. */
private fun hostOf(url: String): String =
    runCatching { java.net.URI(url).host ?: url }.getOrDefault(url)
