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
import androidx.compose.runtime.rememberUpdatedState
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
import com.baba.callvault.transcription.cloud.CloudPreset
import com.baba.callvault.transcription.cloud.TranscriptionService

/**
 * The key field of a cloud service: shown hidden, with a show/hide button. One composable for the transcription rows and the summary
 * rows, which can both be on screen with the OpenRouter key.
 *
 * The key is saved as it is typed (a moment after the last keystroke, off the main thread, sealed by the Keystore, [CloudKeySaver]),
 * saved at once when the field leaves, and read once off the main thread. Every field for the same service follows the key the saver
 * publishes ([CloudKeySaver.current]), so a key typed in one shows at once in the other. The typed key stays out of the saved instance
 * state; after a rotation it comes back from the saver. [onChange] runs when the key shown changes, here or in another field.
 */
@Composable
internal fun CloudKeyField(
    service: TranscriptionService,
    onChange: () -> Unit = {},
    keySaver: CloudKeySaver = CloudKeySaver.shared(LocalContext.current),
) {
    DisposableEffect(service, keySaver) { onDispose { keySaver.flush() } }
    var key by remember(service) { mutableStateOf<String?>(null) }
    // Not saveable: a page restored after rotation or a process death shows the key hidden again.
    var keyVisible by remember(service) { mutableStateOf(false) }
    val changed by rememberUpdatedState(onChange)
    LaunchedEffect(service, keySaver) {
        // Through the saver: a key still being saved wins over the store, and a load that lands after typing began leaves it alone.
        key = CloudKeySaver.fieldAfterLoad(current = key, loaded = keySaver.load(service))
        // Then follow what any field for this service types. Typing here publishes the same text first, so this never undoes it.
        keySaver.current(service).collect { shown ->
            if (shown != null && shown != key) {
                key = shown
                changed()
            }
        }
    }

    OutlinedTextField(
        value = key.orEmpty(),
        onValueChange = {
            if (it != key) keySaver.typed(service, it)
            key = it
            onChange()
        },
        label = {
            Text(
                // Custom gets its own wording: "Your %1$s key" with "your server" read "Your your server key".
                service.preset?.let { stringResource(R.string.transcription_cloud_key_label, it.displayName) }
                    ?: stringResource(R.string.transcription_cloud_key_label_custom)
            )
        },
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
}

/** "Get a <service> key", opening the service's key page. */
@Composable
internal fun CloudGetKeyLink(preset: CloudPreset) {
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
