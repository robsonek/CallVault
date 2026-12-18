/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.baba.callvault.R
import com.baba.callvault.data.settings.OpenRouterSettings
import com.baba.callvault.data.settings.SummaryService
import com.baba.callvault.transcription.cloud.OpenRouterCatalog
import com.baba.callvault.transcription.cloud.TranscriptionService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext

/** The summary choices as stored. */
private data class StoredSummaryChoice(val service: SummaryService, val consent: Boolean, val model: String, val mobileData: Boolean)

/**
 * "Where to summarise": on this phone (the downloadable model below these rows), or an OpenRouter chat model with the user's key.
 * With OpenRouter chosen, the model, the key (the one transcription uses too) and the mobile-data switch open under it.
 *
 * Choosing OpenRouter for the first time asks first and stores nothing until the user agrees; Cancel keeps this phone. Choosing this
 * phone keeps the agreement, so going back to OpenRouter does not ask again. Summaries read these settings when they run; ones
 * already queued keep the network rule they were queued with.
 */
@Composable
internal fun SummaryServiceRows(updateTrigger: Int) {
    val context = LocalContext.current
    // Null until the stored choice is read.
    var service by rememberSaveable { mutableStateOf<SummaryService?>(null) }
    var consent by rememberSaveable { mutableStateOf(false) }
    var model by rememberSaveable { mutableStateOf(OpenRouterSettings.DEFAULT_SUMMARY_MODEL) }
    var mobileData by rememberSaveable { mutableStateOf(false) }
    var askingConsent by rememberSaveable { mutableStateOf(false) }

    // The settings are read and written off the main thread, one step at a time in the order asked, so a re-read never lands
    // between a choice and its write. A write already started finishes even if the rows leave.
    val steps = remember { Channel<suspend (OpenRouterSettings) -> Unit>(Channel.UNLIMITED) }
    LaunchedEffect(steps) {
        val settings = withContext(Dispatchers.IO) { OpenRouterSettings(context) }
        for (step in steps) step(settings)
    }
    fun save(change: OpenRouterSettings.() -> Unit) {
        steps.trySend { withContext(Dispatchers.IO + NonCancellable) { it.change() } }
    }
    LaunchedEffect(updateTrigger) {
        steps.send { settings ->
            val stored = withContext(Dispatchers.IO) {
                settings.run { StoredSummaryChoice(summaryService, summaryConsent, summaryModel, summaryMobileData) }
            }
            service = stored.service
            consent = stored.consent
            model = stored.model
            mobileData = stored.mobileData
        }
    }

    fun choose(option: SummaryService) {
        when {
            service == null || option == service -> Unit
            option == SummaryService.OPENROUTER && !consent -> askingConsent = true
            else -> {
                service = option
                save { summaryService = option }
            }
        }
    }

    SettingsSubHeader(stringResource(R.string.summary_where_title))
    Column(Modifier.selectableGroup()) {
        SummaryService.entries.forEach { option -> SummaryServiceOption(option, selected = option == service) { choose(option) } }
    }

    if (service == SummaryService.OPENROUTER) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().padding(start = 56.dp, end = 16.dp, top = 2.dp, bottom = 12.dp),
        ) {
            OpenRouterModelRow(
                selectedId = model,
                // The picker runs this on IO.
                load = { OpenRouterCatalog.load(OpenRouterSettings(context), OpenRouterCatalog.Kind.SUMMARY, it) },
                onSelect = { picked ->
                    model = picked
                    save { summaryModel = picked }
                },
            )
            CloudKeyField(TranscriptionService.OPENROUTER)
            TranscriptionService.OPENROUTER.preset?.let { CloudGetKeyLink(it) }
        }
        SettingsToggleRow(
            icon = Icons.Filled.SignalCellularAlt,
            label = stringResource(R.string.transcription_cloud_mobile_data),
            checked = mobileData,
            onCheckedChange = { allowed ->
                mobileData = allowed
                save { summaryMobileData = allowed }
            },
        )
    }

    if (askingConsent) {
        SummaryConsentDialog(
            model = model,
            onConfirm = {
                askingConsent = false
                consent = true
                service = SummaryService.OPENROUTER
                save {
                    summaryConsent = true
                    summaryService = SummaryService.OPENROUTER
                }
            },
            onDismiss = { askingConsent = false },
        )
    }
}

@Composable
private fun SummaryServiceOption(option: SummaryService, selected: Boolean, onSelect: () -> Unit) {
    val title = when (option) {
        SummaryService.ON_DEVICE -> stringResource(R.string.summary_where_on_device)
        SummaryService.OPENROUTER -> stringResource(R.string.summary_where_openrouter)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        // Display only; the row owns the tap and the semantics. Colours stated: see the M3-red rule.
        RadioButton(
            selected = selected,
            onClick = null,
            colors = RadioButtonDefaults.colors(
                selectedColor = MaterialTheme.colorScheme.primary,
                unselectedColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
            modifier = Modifier.minimumInteractiveComponentSize(),
        )
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

/** Asked the first time OpenRouter is chosen for summaries. [model] is who the transcripts go to; Cancel stores nothing. */
@Composable
private fun SummaryConsentDialog(model: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val name = TranscriptionService.OPENROUTER.preset?.displayName.orEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.Cloud, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text(stringResource(R.string.summary_cloud_consent_title)) },
        text = { Text(stringResource(R.string.summary_cloud_consent_body, model)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary),
            ) { Text(stringResource(R.string.transcription_cloud_consent_confirm, name)) }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary),
            ) { Text(stringResource(R.string.general_cancel)) }
        },
    )
}
