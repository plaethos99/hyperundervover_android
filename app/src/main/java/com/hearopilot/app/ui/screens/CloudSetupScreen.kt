package com.hearopilot.app.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.hearopilot.app.ui.R
import com.hearopilot.app.ui.components.GradientButton
import com.hearopilot.app.ui.icons.AppIcons

/**
 * Onboarding step: connect Groq (transcription), DeepSeek (answers) and OpenRouter (backup).
 *
 * The default path needs no model downloads. "Use on-device models instead" leads to the
 * existing Parakeet and Gemma download steps.
 *
 * @param onSave Saves the keys and finishes onboarding (a Groq or Cartesia key required, the others optional)
 * @param onUseOnDevice Switches to on-device models and continues to the download steps
 * @param initialGroqKey Pre-filled Groq key
 * @param initialCartesiaKey Pre-filled Cartesia key
 * @param initialDeepSeekKey Pre-filled DeepSeek key
 * @param initialOpenRouterKey Pre-filled OpenRouter key
 */
@Composable
fun CloudSetupScreen(
    onSave: (groqKey: String, cartesiaKey: String, deepSeekKey: String, openRouterKey: String) -> Unit,
    onUseOnDevice: () -> Unit,
    initialGroqKey: String = "",
    initialCartesiaKey: String = "",
    initialDeepSeekKey: String = "",
    initialOpenRouterKey: String = ""
) {
    var groqKey by remember { mutableStateOf(initialGroqKey) }
    var cartesiaKey by remember { mutableStateOf(initialCartesiaKey) }
    var deepSeekKey by remember { mutableStateOf(initialDeepSeekKey) }
    var openRouterKey by remember { mutableStateOf(initialOpenRouterKey) }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Clearance for the floating back arrow.
            Spacer(modifier = Modifier.height(56.dp))

            Icon(AppIcons.Cloud, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(48.dp))
            Text(
                text = stringResource(R.string.cloud_setup_title),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Text(
                text = stringResource(R.string.cloud_setup_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            KeyField(
                value = groqKey,
                onValueChange = { groqKey = it },
                label = stringResource(R.string.cloud_groq_key),
                supporting = stringResource(R.string.cloud_groq_key_hint)
            )
            KeyField(
                value = cartesiaKey,
                onValueChange = { cartesiaKey = it },
                label = stringResource(R.string.cloud_cartesia_key),
                supporting = stringResource(R.string.cloud_cartesia_key_hint)
            )
            KeyField(
                value = deepSeekKey,
                onValueChange = { deepSeekKey = it },
                label = stringResource(R.string.live_assist_deepseek_key),
                supporting = stringResource(R.string.cloud_deepseek_key_hint)
            )
            KeyField(
                value = openRouterKey,
                onValueChange = { openRouterKey = it },
                label = stringResource(R.string.live_assist_openrouter_key),
                supporting = stringResource(R.string.cloud_openrouter_key_hint)
            )

            Text(
                text = stringResource(R.string.cloud_setup_privacy),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            GradientButton(
                text = stringResource(R.string.cloud_setup_continue),
                onClick = { onSave(groqKey.trim(), cartesiaKey.trim(), deepSeekKey.trim(), openRouterKey.trim()) },
                enabled = groqKey.isNotBlank() || cartesiaKey.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            )
            TextButton(onClick = onUseOnDevice) {
                Text(stringResource(R.string.cloud_setup_use_on_device))
            }

            // Clearance for the floating page-dot indicator.
            Spacer(modifier = Modifier.height(56.dp))
        }
    }
}

@Composable
private fun KeyField(value: String, onValueChange: (String) -> Unit, label: String, supporting: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        supportingText = { Text(supporting) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth()
    )
}
