/*
 * StarryPass Android — Non-sensitive Site Policy Presets Screen
 * Copyright (C) 2024-2026 lingyicute
 * Licensed under GNU AGPL-3.0-or-later.
 */
package io.github.lingyicute.starrypass.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.lingyicute.starrypass.R
import io.github.lingyicute.starrypass.crypto.Spv2Mode
import io.github.lingyicute.starrypass.crypto.Spv2Spec
import io.github.lingyicute.starrypass.crypto.Spv2Tier
import io.github.lingyicute.starrypass.data.PreferencesRepository
import io.github.lingyicute.starrypass.data.SitePreset
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

// Keeps the snapshot a dialog was opened with, so stale edits are still rejected after recreation.
private val PresetSnapshotSaver = Saver<SitePreset?, String>(
    save = { preset -> preset?.let { Json.encodeToString(SitePreset.serializer(), it) } },
    restore = { Json.decodeFromString(SitePreset.serializer(), it) }
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PresetsScreen(
    presets: List<SitePreset>,
    onUsePreset: (SitePreset) -> Unit,
    onUpsertPreset: (SitePreset, SitePreset?) -> Unit,
    onRotatePreset: (SitePreset) -> Unit,
    onDeletePreset: (SitePreset) -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var editingPreset by rememberSaveable(stateSaver = PresetSnapshotSaver) { mutableStateOf<SitePreset?>(null) }
    var showEditDialog by rememberSaveable { mutableStateOf(false) }
    var pendingDelete by rememberSaveable(stateSaver = PresetSnapshotSaver) { mutableStateOf<SitePreset?>(null) }

    val listState = rememberLazyListState()
    val search = remember(presets) { PresetSearch(presets) }
    val filtered = remember(search, searchQuery) {
        search.filter(searchQuery)
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 540.dp)
                .fillMaxWidth()
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header card
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.presets_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.presets_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(12.dp))
                FilledTonalButton(
                    onClick = {
                        editingPreset = null
                        showEditDialog = true
                    }
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.presets_add))
                }
            }

            if (presets.isNotEmpty() || searchQuery.isNotEmpty()) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { query ->
                        if (query != searchQuery) {
                            searchQuery = query
                            // Don't anchor new results to a previously visible preset ID.
                            listState.requestScrollToItem(0)
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    placeholder = { Text(stringResource(R.string.presets_search_hint)) },
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (presets.isNotEmpty() && filtered.isEmpty()) {
                Text(
                    text = stringResource(R.string.presets_no_results),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp)
                )
            }

            if (presets.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Bookmarks,
                            contentDescription = null,
                            tint = colorScheme.primary,
                            modifier = Modifier.size(40.dp)
                        )
                        Text(
                            text = stringResource(R.string.presets_empty_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.presets_empty_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(filtered, key = { it.id }) { preset ->
                        Surface(
                            shape = RoundedCornerShape(24.dp),
                            color = colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.55f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = preset.displayName,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colorScheme.onSurface
                                        )
                                        if (Spv2Spec.ecmaTrim(preset.alias).isNotEmpty()) {
                                            Text(
                                                text = stringResource(R.string.autofill_prompt_subtitle_code, preset.code),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colorScheme.primary
                                            )
                                        }
                                    }
                                    Row {
                                        IconButton(
                                            onClick = {
                                                editingPreset = preset
                                                showEditDialog = true
                                            }
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.Edit,
                                                contentDescription = stringResource(R.string.preset_dialog_edit_title)
                                            )
                                        }
                                        IconButton(onClick = { pendingDelete = preset }) {
                                            Icon(
                                                imageVector = Icons.Outlined.DeleteOutline,
                                                contentDescription = stringResource(R.string.action_delete),
                                                tint = colorScheme.error
                                            )
                                        }
                                    }
                                }

                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    AssistChip(
                                        onClick = { onUsePreset(preset) },
                                        label = {
                                            Text(
                                                stringResource(
                                                    R.string.policy_summary_short,
                                                    preset.length,
                                                    modeLabelText(preset.mode),
                                                    preset.counter,
                                                    tierShortLabelText(preset.tier)
                                                )
                                            )
                                        }
                                    )
                                    if (preset.autofillDomain.isNotEmpty()) {
                                        AssistChip(
                                            onClick = { onUsePreset(preset) },
                                            label = { Text(preset.autofillDomain) }
                                        )
                                    }
                                    if (preset.autofillPackage.isNotEmpty()) {
                                        AssistChip(
                                            onClick = { onUsePreset(preset) },
                                            label = { Text(preset.autofillPackage) }
                                        )
                                    }
                                }

                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = { onRotatePreset(preset) },
                                        enabled = preset.counter < Spv2Spec.MAX_COUNTER
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Autorenew,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(
                                            if (preset.counter >= Spv2Spec.MAX_COUNTER) R.string.preset_rotation_limit_button
                                            else R.string.preset_rotate_plus_one
                                        ))
                                    }
                                    Button(onClick = { onUsePreset(preset) }) {
                                        Icon(
                                            imageVector = Icons.Outlined.PlayArrow,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.action_apply))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showEditDialog) {
        PresetEditDialog(
            initial = editingPreset,
            existingPresets = presets,
            onDismiss = { showEditDialog = false },
            onConfirm = { updated ->
                onUpsertPreset(updated, editingPreset)
                showEditDialog = false
            }
        )
    }

    // A deleted rotation counter cannot be recovered, so never delete on a single tap.
    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.preset_delete_confirm_title)) },
            text = { Text(stringResource(R.string.preset_delete_confirm_message, target.displayName)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeletePreset(target)
                        pendingDelete = null
                    }
                ) {
                    Text(stringResource(R.string.action_delete), color = colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PresetEditDialog(
    initial: SitePreset?,
    existingPresets: List<SitePreset>,
    onDismiss: () -> Unit,
    onConfirm: (SitePreset) -> Unit
) {
    val focusManager = LocalFocusManager.current
    var code by rememberSaveable { mutableStateOf(initial?.code ?: "") }
    var alias by rememberSaveable { mutableStateOf(initial?.alias ?: "") }
    var length by rememberSaveable { mutableIntStateOf(Spv2Spec.clampLength(initial?.length)) }
    var mode by rememberSaveable { mutableStateOf(initial?.mode ?: Spv2Mode.FULL) }
    var counter by rememberSaveable { mutableIntStateOf(Spv2Spec.clampCounter(initial?.counter)) }
    var counterText by remember(counter) { mutableStateOf(counter.toString()) }
    var tier by rememberSaveable { mutableStateOf(initial?.tier ?: Spv2Tier.STANDARD) }
    var domain by rememberSaveable { mutableStateOf(initial?.autofillDomain ?: "") }
    var pkg by rememberSaveable { mutableStateOf(initial?.autofillPackage ?: "") }
    val isCounterValid = parseRotationCounter(counterText) == counter
    // Saving under a code that another preset owns replaces that preset, silently discarding its
    // rotation counter; require the user to edit or delete the other entry explicitly instead.
    val trimmedCode = remember(code) { Spv2Spec.ecmaTrim(code) }
    val isCodeTaken = remember(existingPresets, trimmedCode, initial?.id) {
        trimmedCode.isNotEmpty() && existingPresets.any { it.code == trimmedCode && it.id != initial?.id }
    }
    val trimmedDomain = remember(domain) { Spv2Spec.ecmaTrim(domain) }
    val normalizedDomain = remember(trimmedDomain) { PreferencesRepository.normalizeDomain(trimmedDomain) }
    val isDomainInvalid = trimmedDomain.isNotEmpty() && normalizedDomain.isEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (initial == null) R.string.preset_dialog_add_title else R.string.preset_dialog_edit_title
                )
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it },
                    singleLine = true,
                    isError = isCodeTaken,
                    supportingText = if (isCodeTaken) {
                        { Text(stringResource(R.string.preset_code_taken)) }
                    } else {
                        null
                    },
                    label = { Text(stringResource(R.string.field_code_label)) },
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = alias,
                    onValueChange = { alias = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.preset_field_alias)) },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = stringResource(R.string.policy_length_label, length),
                    style = MaterialTheme.typography.labelMedium
                )
                Slider(
                    value = length.toFloat(),
                    onValueChange = { length = it.roundToInt() },
                    valueRange = Spv2Spec.MIN_LENGTH.toFloat()..Spv2Spec.MAX_LENGTH.toFloat()
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    Spv2Mode.entries.forEachIndexed { idx, m ->
                        SegmentedButton(
                            selected = mode == m,
                            onClick = {
                                if (mode != m) {
                                    if (m == Spv2Mode.PIN && length > 8) length = 6
                                    else if (mode == Spv2Mode.PIN && length <= 8) length = 16
                                    mode = m
                                }
                            },
                            shape = SegmentedButtonDefaults.itemShape(idx, Spv2Mode.entries.size)
                        ) {
                            Text(modeLabelText(m), maxLines = 1)
                        }
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = counterText,
                        onValueChange = { raw ->
                            counterText = raw
                            parseRotationCounter(raw)?.let { counter = it }
                        },
                        singleLine = true,
                        isError = counterText.isNotEmpty() && !isCounterValid,
                        label = { Text("#") },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                counterText = counter.toString()
                                focusManager.clearFocus()
                            }
                        ),
                        modifier = Modifier
                            .width(96.dp)
                            .onFocusChanged { focus ->
                                if (!focus.isFocused) counterText = counter.toString()
                            }
                    )
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.weight(1f)) {
                        SegmentedButton(
                            selected = tier == Spv2Tier.STANDARD,
                            onClick = { tier = Spv2Tier.STANDARD },
                            shape = SegmentedButtonDefaults.itemShape(0, 2)
                        ) {
                            Text(tierShortLabelText(Spv2Tier.STANDARD), maxLines = 1)
                        }
                        SegmentedButton(
                            selected = tier == Spv2Tier.PARANOID,
                            onClick = { tier = Spv2Tier.PARANOID },
                            shape = SegmentedButtonDefaults.itemShape(1, 2)
                        ) {
                            Text(tierShortLabelText(Spv2Tier.PARANOID), maxLines = 1)
                        }
                    }
                }
                OutlinedTextField(
                    value = domain,
                    onValueChange = { domain = it },
                    singleLine = true,
                    isError = isDomainInvalid,
                    label = { Text(stringResource(R.string.preset_field_domain)) },
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = pkg,
                    onValueChange = { pkg = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.preset_field_package)) },
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                enabled = trimmedCode.isNotEmpty() && !isCodeTaken && !isDomainInvalid && isCounterValid,
                onClick = {
                    val ctr = Spv2Spec.clampCounter(counter)
                    val result = (initial ?: SitePreset(code = code)).copy(
                        code = trimmedCode,
                        alias = Spv2Spec.ecmaTrim(alias),
                        length = Spv2Spec.clampLength(length),
                        modeKey = mode.key,
                        counter = ctr,
                        tierKey = tier.key,
                        autofillDomain = normalizedDomain,
                        autofillPackage = Spv2Spec.ecmaTrim(pkg)
                    )
                    onConfirm(result)
                }
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}
