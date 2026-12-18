/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.ui.screens

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.baba.callvault.R
import com.baba.callvault.transcription.cloud.CloudKeySaver
import com.baba.callvault.transcription.cloud.TranscriptionService

/**
 * The OpenRouter key field and where to get a key, for the summary rows. It is the one key transcription uses too.
 *
 * As on the transcription rows: the key is saved as it is typed (a moment after the last keystroke, off the main thread, sealed by
 * the Keystore, [CloudKeySaver]), saved at once when the field leaves, and read once off the main thread. The typed key stays out of
 * the saved instance state; after a rotation it comes back from the saver.
 */
@Composable
internal fun OpenRouterKeyField() {
    val context = LocalContext.current
    val service = TranscriptionService.OPENROUTER
    val name = service.preset?.displayName.orEmpty()
    val keySaver = remember { CloudKeySaver.shared(context) }
    DisposableEffect(Unit) { onDispose { keySaver.flush() } }
    var key by remember { mutableStateOf<String?>(null) }
    var keyVisible by rememberSaveable { mutableStateOf(false) }
    // Through the saver: a key still being saved wins over the store, and a load that lands after typing began leaves it alone.
    LaunchedEffect(Unit) { key = CloudKeySaver.fieldAfterLoad(current = key, loaded = keySaver.load(service)) }

    OutlinedTextField(
        value = key.orEmpty(),
        onValueChange = {
            if (it != key) keySaver.typed(service, it)
            key = it
        },
        label = { Text(stringResource(R.string.transcription_cloud_key_label, name)) },
        singleLine = true,
        visualTransformation = if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        trailingIcon = {
            IconButton(onClick = { keyVisible = !keyVisible }) {
                Icon(
                    imageVector = if (keyVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                    contentDescription = stringResource(
                        if (keyVisible) R.string.transcription_cloud_key_hide else R.string.transcription_cloud_key_show
                    ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        colors = fieldColors(),
        modifier = Modifier.fillMaxWidth(),
    )

    service.preset?.let { preset ->
        val uriHandler = LocalUriHandler.current
        TextButton(
            onClick = { runCatching { uriHandler.openUri(preset.keyPageUrl) } },
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary),
        ) {
            Text(stringResource(R.string.transcription_cloud_get_key, preset.displayName))
            Spacer(Modifier.width(6.dp))
            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
        }
    }
}
