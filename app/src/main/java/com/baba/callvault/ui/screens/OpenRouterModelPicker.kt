/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */


package com.baba.callvault.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.baba.callvault.R
import com.baba.callvault.transcription.cloud.OpenRouterModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the open dialog shows of the list: still loading, the models, or the reason there are none. */
private sealed interface ModelList {
    data object Loading : ModelList
    data class Loaded(val models: List<OpenRouterModel>) : ModelList
    data object Failed : ModelList
}

/**
 * A settings row "Model: <id>" that opens a searchable list of OpenRouter models. It knows nothing of what the model is
 * for: [load] fetches the list (blocking, run here on IO; `refresh` asks for a fresh copy), [onSelect] gets the chosen id.
 * A failed load leaves the selection as it was.
 */
@Composable
internal fun OpenRouterModelRow(
    selectedId: String,
    load: suspend (refresh: Boolean) -> List<OpenRouterModel>,
    onSelect: (String) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().clickable { open = true }.padding(vertical = 12.dp),
    ) {
        Text(stringResource(R.string.openrouter_model_label), style = MaterialTheme.typography.bodyLarge)
        Text(
            selectedId,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
    }
    if (open) {
        OpenRouterModelDialog(
            selectedId = selectedId,
            load = load,
            onSelect = {
                open = false
                onSelect(it)
            },
            onDismiss = { open = false },
        )
    }
}

@Composable
private fun OpenRouterModelDialog(
    selectedId: String,
    load: suspend (refresh: Boolean) -> List<OpenRouterModel>,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    // 0 is the first open (the stored list is fine); each tap on refresh asks for a fresh one.
    var refreshes by rememberSaveable { mutableStateOf(0) }
    val list by produceState<ModelList>(ModelList.Loading, refreshes) {
        value = ModelList.Loading
        value = try {
            ModelList.Loaded(withContext(Dispatchers.IO) { load(refreshes > 0) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ModelList.Failed
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.openrouter_model_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.openrouter_model_search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                when (val l = list) {
                    ModelList.Loading -> CircularProgressIndicator()
                    ModelList.Failed -> Text(
                        stringResource(R.string.openrouter_model_load_failed),
                        color = MaterialTheme.colorScheme.error,
                    )
                    is ModelList.Loaded -> {
                        val shown = l.models.filter { it.id.contains(query.trim(), true) || it.name.contains(query.trim(), true) }
                        LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                            items(shown, key = { it.id }) { m ->
                                Column(Modifier.fillMaxWidth().clickable { onSelect(m.id) }.padding(vertical = 8.dp)) {
                                    Text(
                                        m.id,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = if (m.id == selectedId) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    )
                                    if (m.name.isNotBlank() && m.name != m.id) {
                                        Text(m.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { refreshes++ }) { Text(stringResource(R.string.openrouter_model_refresh)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.general_cancel)) }
        },
    )
}
