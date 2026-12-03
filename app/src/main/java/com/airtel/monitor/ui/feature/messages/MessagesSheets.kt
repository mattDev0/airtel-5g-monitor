@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class
)

package com.airtel.monitor.ui.feature.messages

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.airtel.monitor.R
import com.airtel.monitor.core.util.Phase71Validators
import com.airtel.monitor.core.util.SmsValidators
import com.airtel.monitor.data.model.SmsFolder
import com.airtel.monitor.data.model.SmsMessage
import com.airtel.monitor.data.model.SmsSettingsConfig
import com.airtel.monitor.ui.designsystem.SettingSwitchRow
import com.airtel.monitor.ui.theme.AirtelTheme
import com.airtel.monitor.ui.theme.TabularMonospace

@Composable
internal fun MessageDetailSheet(
    message: SmsMessage,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onReply: (String) -> Unit,
    onForward: (String) -> Unit,
    onDeleteRequest: (SmsMessage) -> Unit
) {
    val spacing = AirtelTheme.spacing
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = AirtelTheme.shapes.sheet,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacing.xl)
                .padding(bottom = spacing.xl),
            verticalArrangement = Arrangement.spacedBy(spacing.md)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
                Text(
                    text = message.phoneNumber,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                if (message.timestamp.isNotBlank()) {
                    Text(
                        text = message.timestamp,
                        style = MaterialTheme.typography.labelMedium.merge(TabularMonospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Surface(
                shape = AirtelTheme.shapes.tile,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = message.text.ifBlank { "-" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(spacing.lg)
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm)
            ) {
                if (message.folder == SmsFolder.INBOX) {
                    FilledTonalButton(
                        onClick = { onReply(message.phoneNumber) },
                        enabled = !isBusy,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Reply, contentDescription = null)
                        Spacer(Modifier.width(spacing.xs))
                        Text(stringResource(R.string.messages_reply))
                    }
                }
                OutlinedButton(
                    onClick = { onForward(message.text) },
                    enabled = !isBusy,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null)
                    Spacer(Modifier.width(spacing.xs))
                    Text(stringResource(R.string.messages_forward))
                }
            }

            OutlinedButton(
                onClick = { onDeleteRequest(message) },
                enabled = !isBusy,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = null)
                Spacer(Modifier.width(spacing.xs))
                Text(stringResource(R.string.messages_delete))
            }
        }
    }
}

@Composable
internal fun ComposeSmsSheet(
    initialPhone: String,
    initialBody: String,
    maxWeightedLength: Int,
    isBusy: Boolean,
    serverMessage: String?,
    serverMessageIsError: Boolean = false,
    onDismiss: () -> Unit,
    onRequestSend: (phone: String, body: String) -> Unit
) {
    val spacing = AirtelTheme.spacing
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    var phone by remember(initialPhone) { mutableStateOf(initialPhone) }
    var body by remember(initialBody) { mutableStateOf(initialBody) }
    var validationError by remember { mutableStateOf<String?>(null) }
    val effectiveLimit = maxWeightedLength.coerceIn(1, 4096)
    val weightedCount = SmsValidators.weightedSmsLength(body)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = AirtelTheme.shapes.sheet,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacing.xl)
                .padding(bottom = spacing.xl),
            verticalArrangement = Arrangement.spacedBy(spacing.md)
        ) {
            Text(
                text = stringResource(R.string.messages_compose),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )

            OutlinedTextField(
                value = phone,
                onValueChange = {
                    phone = it
                    validationError = null
                },
                label = { Text(stringResource(R.string.messages_recipient_label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                modifier = Modifier.fillMaxWidth(),
                shape = AirtelTheme.shapes.input
            )

            OutlinedTextField(
                value = body,
                onValueChange = {
                    body = it
                    validationError = null
                },
                label = { Text(stringResource(R.string.messages_body_label)) },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
                shape = AirtelTheme.shapes.input
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Text(
                    text = stringResource(R.string.messages_length_fmt, weightedCount, effectiveLimit),
                    style = MaterialTheme.typography.labelSmall.merge(TabularMonospace),
                    color = if (weightedCount > effectiveLimit) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }

            val err = validationError ?: serverMessage?.takeIf { serverMessageIsError }
            if (err != null) {
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(
                    onClick = onDismiss,
                    enabled = !isBusy,
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
                Spacer(Modifier.width(spacing.sm))
                Button(
                    onClick = {
                        val phoneErr = SmsValidators.validatePhoneNumber(phone)
                        if (phoneErr != null) {
                            validationError = phoneErr
                            return@Button
                        }
                        val bodyErr = SmsValidators.validateSmsBody(body, effectiveLimit)
                        if (bodyErr != null) {
                            validationError = bodyErr
                            return@Button
                        }
                        onRequestSend(phone.trim(), body)
                    },
                    enabled = !isBusy,
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.messages_send_btn))
                }
            }
        }
    }
}

@Composable
internal fun SmsSettingsSheet(
    settings: SmsSettingsConfig,
    isBusy: Boolean,
    serverMessage: String?,
    serverMessageIsError: Boolean = false,
    onDismiss: () -> Unit,
    onSave: (enabled: Boolean, smscNumber: String, maxSize: Int) -> Unit
) {
    val spacing = AirtelTheme.spacing
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    var smsEnabled by remember(settings) { mutableStateOf(settings.smsEnabled) }
    var smscNumber by remember(settings) { mutableStateOf(settings.smscNumber) }
    var maxSizeText by remember(settings) { mutableStateOf(settings.maxSize.toString()) }
    var validationError by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = AirtelTheme.shapes.sheet,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacing.xl)
                .padding(bottom = spacing.xl),
            verticalArrangement = Arrangement.spacedBy(spacing.md)
        ) {
            Text(
                text = stringResource(R.string.messages_settings_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )

            SettingSwitchRow(
                title = stringResource(R.string.messages_settings_enable),
                subtitle = stringResource(R.string.messages_settings_enable_desc),
                checked = smsEnabled,
                enabled = !isBusy,
                onCheckedChange = { smsEnabled = it }
            )

            OutlinedTextField(
                value = maxSizeText,
                onValueChange = {
                    maxSizeText = it
                    validationError = null
                },
                label = { Text(stringResource(R.string.messages_settings_max_size)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
                shape = AirtelTheme.shapes.input
            )

            OutlinedTextField(
                value = smscNumber,
                onValueChange = {
                    smscNumber = it
                    validationError = null
                },
                enabled = settings.smscEditable && !isBusy,
                label = { Text(stringResource(R.string.messages_settings_smsc)) },
                supportingText = if (!settings.smscEditable) {
                    { Text(stringResource(R.string.messages_settings_smsc_locked)) }
                } else {
                    null
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                modifier = Modifier.fillMaxWidth(),
                shape = AirtelTheme.shapes.input
            )

            val err = validationError ?: serverMessage?.takeIf { serverMessageIsError }
            if (err != null) {
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(
                    onClick = onDismiss,
                    enabled = !isBusy,
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
                Spacer(Modifier.width(spacing.sm))
                Button(
                    onClick = {
                        val sizeErr = SmsValidators.validateSmsMaxSize(maxSizeText)
                        if (sizeErr != null) {
                            validationError = sizeErr
                            return@Button
                        }
                        if (settings.smscEditable) {
                            val smscErr = SmsValidators.validateSmscNumber(smscNumber, required = false)
                            if (smscErr != null) {
                                validationError = smscErr
                                return@Button
                            }
                        }
                        onSave(smsEnabled, smscNumber.trim(), maxSizeText.trim().toInt())
                    },
                    enabled = !isBusy,
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.action_save))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UssdDialerSheet(
    isBusy: Boolean,
    responseText: String,
    needReply: Boolean,
    errorMessage: String?,
    shortcuts: List<String>,
    onDismiss: () -> Unit,
    onSendUssd: (codeOrReply: String, isReply: Boolean) -> Unit,
    onSendPreset: (subcmd: String) -> Unit,
    onCancelSession: () -> Unit,
    onAddShortcut: (String) -> Unit,
    onRemoveShortcut: (String) -> Unit
) {
    val spacing = AirtelTheme.spacing
    val colors = AirtelTheme.colors
    var codeText by remember { mutableStateOf("") }
    var replyText by remember { mutableStateOf("") }
    var validationError by remember { mutableStateOf<String?>(null) }

    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = AirtelTheme.shapes.sheet,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacing.xl)
                .padding(bottom = spacing.xl),
            verticalArrangement = Arrangement.spacedBy(spacing.md)
        ) {
            Text(
                text = stringResource(R.string.messages_ussd_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(R.string.messages_ussd_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            OutlinedTextField(
                value = codeText,
                onValueChange = {
                    codeText = it
                    validationError = null
                },
                label = { Text(stringResource(R.string.messages_ussd_code_label)) },
                enabled = !isBusy,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                modifier = Modifier.fillMaxWidth(),
                shape = AirtelTheme.shapes.input
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm)
            ) {
                Button(
                    onClick = {
                        val err = Phase71Validators.validateUssdInput(codeText, isReply = false)
                        if (err != null) {
                            validationError = err
                        } else {
                            onSendUssd(codeText.trim(), false)
                        }
                    },
                    enabled = !isBusy,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.messages_ussd_dial_btn))
                }
                OutlinedButton(
                    onClick = {
                        val err = Phase71Validators.validateUssdInput(codeText, isReply = false)
                        if (err != null) {
                            validationError = err
                        } else {
                            onAddShortcut(codeText.trim())
                        }
                    },
                    enabled = !isBusy && codeText.isNotBlank()
                ) {
                    Icon(Icons.Rounded.BookmarkAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(spacing.xs))
                    Text(stringResource(R.string.messages_ussd_add_shortcut))
                }
            }

            if (shortcuts.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.messages_ussd_shortcuts_label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(spacing.xs)
                ) {
                    shortcuts.forEach { shortcut ->
                        FilterChip(
                            selected = codeText.trim() == shortcut,
                            onClick = {
                                codeText = shortcut
                                validationError = null
                            },
                            enabled = !isBusy,
                            label = { Text(shortcut, style = TabularMonospace) },
                            trailingIcon = {
                                IconButton(
                                    onClick = { onRemoveShortcut(shortcut) },
                                    enabled = !isBusy
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Remove shortcut $shortcut",
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        )
                    }
                }
            }

            Text(
                text = stringResource(R.string.messages_ussd_presets_label),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                verticalArrangement = Arrangement.spacedBy(spacing.xs)
            ) {
                listOf("2" to "Quick Action 1", "3" to "Quick Action 2", "4" to "Quick Action 3").forEach { (subcmd, label) ->
                    FilledTonalButton(
                        onClick = { onSendPreset(subcmd) },
                        enabled = !isBusy
                    ) {
                        Text(label)
                    }
                }
            }

            if (isBusy) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.sm)
                ) {
                    LoadingIndicator(modifier = Modifier.size(22.dp))
                    Text(
                        text = stringResource(R.string.messages_ussd_waiting),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (responseText.isNotBlank()) {
                Surface(
                    shape = AirtelTheme.shapes.tile,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = responseText,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(spacing.md)
                    )
                }
            }

            if (needReply) {
                OutlinedTextField(
                    value = replyText,
                    onValueChange = {
                        replyText = it
                        validationError = null
                    },
                    label = { Text(stringResource(R.string.messages_ussd_reply_label)) },
                    enabled = !isBusy,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = AirtelTheme.shapes.input
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(spacing.sm)
                ) {
                    OutlinedButton(
                        onClick = onCancelSession,
                        enabled = !isBusy,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.messages_ussd_cancel_btn))
                    }
                    Button(
                        onClick = {
                            val err = Phase71Validators.validateUssdInput(replyText, isReply = true)
                            if (err != null) {
                                validationError = err
                            } else {
                                onSendUssd(replyText.trim(), true)
                                replyText = ""
                            }
                        },
                        enabled = !isBusy,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.messages_ussd_reply_btn))
                    }
                }
            }

            val shownError = validationError ?: errorMessage
            if (!shownError.isNullOrBlank()) {
                Text(
                    text = shownError,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.error
                )
            }
        }
    }
}
