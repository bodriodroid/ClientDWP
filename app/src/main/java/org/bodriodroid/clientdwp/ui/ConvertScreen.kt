package org.bodriodroid.clientdwp.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.QueueMusic
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.bodriodroid.clientdwp.engine.ConversionOptions
import org.bodriodroid.clientdwp.engine.ExportFormat
import org.bodriodroid.clientdwp.engine.ExportPlanner
import org.bodriodroid.clientdwp.engine.FolderMode
import org.bodriodroid.clientdwp.engine.SplitMode
import org.bodriodroid.clientdwp.engine.MidiTables
import org.bodriodroid.clientdwp.engine.NamePattern
import org.bodriodroid.clientdwp.engine.PresetFilter
import org.bodriodroid.clientdwp.engine.PresetSummary
import org.bodriodroid.clientdwp.engine.SelectableSourceItem
import org.bodriodroid.clientdwp.engine.Sf2Parser
import org.bodriodroid.clientdwp.engine.Sf2Preset
import org.bodriodroid.clientdwp.engine.SourceFormat
import org.bodriodroid.clientdwp.ui.theme.LocalStudioColors
import org.bodriodroid.clientdwp.ui.theme.MonoFontFamily
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConvertScreen(
    state: MainUiState,
    strings: UiStrings,
    onPickSf2: () -> Unit,
    onGenerateDemo: () -> Unit,
    onSearchChange: (String) -> Unit,
    onFilterChange: (PresetFilter) -> Unit,
    onBankFilterChange: (Int?) -> Unit,
    onTogglePreset: (Int) -> Unit,
    onToggleFavorite: (Sf2Preset) -> Unit,
    onSetCustomFolder: (Int, String?) -> Unit,
    onSelectAll: () -> Unit,
    onSelectNone: () -> Unit,
    onSelectMelodic: () -> Unit,
    onSelectFavorites: () -> Unit,
    onAuditionPreset: (Sf2Preset) -> Unit,
    onUpdateOptions: ((ConversionOptions) -> ConversionOptions) -> Unit,
    onExportZip: () -> Unit,
    onExportFolders: () -> Unit,
    onExportCsv: () -> Unit,
    onSaveSettingsJson: () -> Unit,
    onLoadSettingsJson: () -> Unit,
    onClearLogs: () -> Unit,
    onCancelBusy: () -> Unit,
    onGrantSourceFolder: () -> Unit,
    onClearSourceFolder: () -> Unit,
    onSourceSearchChange: (String) -> Unit,
    onToggleSourceItem: (String) -> Unit,
    onSelectAllSourceItems: () -> Unit,
    onSelectNoSourceItems: () -> Unit,
    onLoadSourceItem: (SelectableSourceItem) -> Unit,
    onBatchExportSourceZip: () -> Unit,
    onCloseSourceSelector: () -> Unit,
    modifier: Modifier = Modifier
) {
    var optionsExpanded by remember { mutableStateOf(true) }
    var dspExpanded by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<PresetSummary?>(null) }
    var expandedFolders by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showAllFolders by remember { mutableStateOf(false) }

    val filteredPresets = remember(
        state.presetSummaries,
        state.searchQuery,
        state.presetFilter,
        state.bankFilter
    ) {
        val q = state.searchQuery.trim().lowercase(Locale.getDefault())
        state.presetSummaries.filter { s ->
            val passFilter = when (state.presetFilter) {
                PresetFilter.ALL -> true
                PresetFilter.MELODIC -> !s.isDrum
                PresetFilter.DRUMS -> s.isDrum
                PresetFilter.FAVORITES -> s.isFavorite
            }
            val passBank = state.bankFilter == null || s.preset.bank == state.bankFilter
            val passQ = q.isEmpty() ||
                s.displayName.lowercase(Locale.getDefault()).contains(q) ||
                s.preset.name.lowercase(Locale.getDefault()).contains(q) ||
                s.moduleName.lowercase(Locale.getDefault()).contains(q) ||
                s.folderName.lowercase(Locale.getDefault()).contains(q) ||
                s.category.lowercase(Locale.getDefault()).contains(q) ||
                s.preset.bank.toString().contains(q) ||
                s.preset.program.toString().contains(q)
            passFilter && passBank && passQ
        }
    }

    // Rename Folder Dialog
    renameTarget?.let { target ->
        var text by remember(target.preset.index) { mutableStateOf(target.folderName) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text(strings.renameFolderTitle) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "${target.displayName} (${target.moduleName})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        placeholder = { Text(strings.renameFolderHint) },
                        singleLine = true,
                        leadingIcon = { Icon(Icons.Outlined.Folder, contentDescription = null) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("rename_folder_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onSetCustomFolder(target.preset.index, text)
                        renameTarget = null
                    },
                    modifier = Modifier.testTag("rename_folder_save")
                ) { Text(strings.saveLabel) }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (target.hasCustomFolder) {
                        TextButton(onClick = {
                            onSetCustomFolder(target.preset.index, null)
                            renameTarget = null
                        }) { Text(strings.resetAutoLabel) }
                    }
                    TextButton(onClick = { renameTarget = null }) { Text(strings.cancelLabel) }
                }
            }
        )
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Hero SF2 Picker Card
        item {
            val glow = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                color = MaterialTheme.colorScheme.surface
            ) {
                Column(
                    modifier = Modifier
                        .background(
                            Brush.radialGradient(
                                colors = listOf(glow, Color.Transparent),
                                radius = 760f
                            )
                        )
                        .padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AudioFile,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = state.sf2?.fileName ?: strings.pickSf2Title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = strings.pickSf2Subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = onPickSf2,
                            enabled = !state.isBusy,
                            modifier = Modifier.testTag("pick_sf2_button")
                        ) {
                            Icon(Icons.Outlined.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(strings.pickSf2Btn)
                        }
                        OutlinedButton(
                            onClick = onGenerateDemo,
                            enabled = !state.isBusy,
                            modifier = Modifier.testTag("demo_sf2_button")
                        ) {
                            Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(strings.demoBtn)
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    // Explicit SAF folder permission button for SFZ / NKI sample folders
                    if (state.sourceFolderName == null) {
                        TextButton(
                            onClick = onGrantSourceFolder,
                            enabled = !state.isBusy,
                            modifier = Modifier.testTag("grant_source_folder_button")
                        ) {
                            Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(strings.grantFolderBtn)
                        }
                    } else {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Outlined.FolderOpen,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = strings.grantedFolderFmt(state.sourceFolderName),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.clickable(enabled = !state.isBusy) { onGrantSourceFolder() }
                                )
                                IconButton(
                                    onClick = onClearSourceFolder,
                                    modifier = Modifier.testTag("clear_source_folder_button")
                                ) {
                                    Icon(
                                        Icons.Outlined.Close,
                                        contentDescription = strings.clearFolderCd,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }

                    if (state.sf2 == null) {
                        Spacer(Modifier.height(10.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf("SF2", "SF3", "SFZ", "NKI", "ISO", "ZIP").forEach { fmt ->
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
                                ) {
                                    Text(
                                        text = fmt,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                        if (state.sourceFolderName == null) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = strings.folderPermissionHint,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        Spacer(Modifier.height(14.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            StatTile(state.presets.size.toString(), strings.presets, Modifier.weight(1f))
                            StatTile(Sf2Parser.usableInstrumentCount(state.sf2).toString(), strings.instruments, Modifier.weight(1f))
                            StatTile(Sf2Parser.usableSampleCount(state.sf2).toString(), strings.samples, Modifier.weight(1f))
                            StatTile(state.sf2SizeLabel, strings.sf2Size, Modifier.weight(1f))
                        }
                        if (state.isHeavySf2) {
                            Spacer(Modifier.height(10.dp))
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.WarningAmber,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = strings.heavySf2WarningFmt(state.sf2SizeLabel),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Source Container File Selector (ZIP packs, SAF folders, Akai ISO discs)
        if (state.sourceItems.isNotEmpty()) {
            item {
                val selectedSourceCount = state.sourceItems.count { it.selected }
                val filteredSourceItems = remember(state.sourceItems, state.sourceSearchQuery) {
                    val q = state.sourceSearchQuery.trim().lowercase(Locale.getDefault())
                    if (q.isEmpty()) state.sourceItems
                    else state.sourceItems.filter {
                        it.displayName.lowercase(Locale.getDefault()).contains(q) ||
                            it.relativePath.lowercase(Locale.getDefault()).contains(q)
                    }
                }
                val kindBadge = when (state.sourceContainerKind) {
                    SourceFormat.ZIP -> strings.sourceBadgeZip
                    SourceFormat.AKAI_ISO -> strings.sourceBadgeIso
                    else -> strings.sourceBadgeFolder
                }
                StudioCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer
                                ) {
                                    Text(
                                        text = kindBadge,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                                Text(
                                    text = strings.sourceSelectorTitle,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = "${state.sourceContainerName.orEmpty()} · ${strings.sourceSelectorSelectedFmt(selectedSourceCount, state.sourceItems.size)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(
                            onClick = onCloseSourceSelector,
                            modifier = Modifier.testTag("close_source_selector_button")
                        ) {
                            Icon(Icons.Outlined.Close, contentDescription = strings.sourceCloseCd)
                        }
                    }

                    if (state.sourceItems.size > 5) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = state.sourceSearchQuery,
                            onValueChange = onSourceSearchChange,
                            placeholder = { Text(strings.sourceSearchHint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                            trailingIcon = if (state.sourceSearchQuery.isNotEmpty()) {
                                {
                                    IconButton(onClick = { onSourceSearchChange("") }) {
                                        Icon(Icons.Outlined.Close, contentDescription = strings.clearSearchCd)
                                    }
                                }
                            } else null,
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("source_search_input")
                        )
                    }

                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = onSelectAllSourceItems, modifier = Modifier.testTag("source_select_all")) {
                            Text(strings.selAll)
                        }
                        TextButton(onClick = onSelectNoSourceItems, modifier = Modifier.testTag("source_select_none")) {
                            Text(strings.selNone)
                        }
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                    ) {
                        items(filteredSourceItems, key = { it.id }) { src ->
                            SourceItemRow(
                                item = src,
                                strings = strings,
                                enabled = !state.isBusy,
                                onToggle = { onToggleSourceItem(src.id) },
                                onLoad = { onLoadSourceItem(src) }
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = onBatchExportSourceZip,
                        enabled = selectedSourceCount > 0 && !state.isBusy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("batch_export_zip_button")
                    ) {
                        Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "${strings.sourceBatchZipBtn} ($selectedSourceCount)",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Preset Picker Card
        if (state.sf2 != null) {
            item {
                StudioCard {
                    SectionHeader(
                        icon = Icons.Outlined.QueueMusic,
                        title = strings.selectedFmt(state.selectedPresetIndices.size, state.presets.size),
                        trailing = {
                            Text(
                                text = "~${state.estimatedOutputSizeLabel}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = state.searchQuery,
                        onValueChange = onSearchChange,
                        placeholder = { Text(strings.searchHint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                        trailingIcon = if (state.searchQuery.isNotEmpty()) {
                            {
                                IconButton(
                                    onClick = { onSearchChange("") },
                                    modifier = Modifier.testTag("clear_search_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = strings.clearSearchCd
                                    )
                                }
                            }
                        } else null,
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("preset_search_input")
                    )
                    Spacer(Modifier.height(8.dp))

                    // Smart Filter Row (All / Melodic / Drums / Favorites + Bank filter)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = state.presetFilter == PresetFilter.ALL && state.bankFilter == null,
                            onClick = {
                                onFilterChange(PresetFilter.ALL)
                                onBankFilterChange(null)
                            },
                            label = { Text(strings.filterAll) }
                        )
                        FilterChip(
                            selected = state.presetFilter == PresetFilter.MELODIC,
                            onClick = { onFilterChange(PresetFilter.MELODIC) },
                            label = { Text(strings.selMelodic) }
                        )
                        FilterChip(
                            selected = state.presetFilter == PresetFilter.DRUMS,
                            onClick = { onFilterChange(PresetFilter.DRUMS) },
                            label = { Text(strings.filterDrums) }
                        )
                        FilterChip(
                            selected = state.presetFilter == PresetFilter.FAVORITES,
                            onClick = { onFilterChange(PresetFilter.FAVORITES) },
                            leadingIcon = {
                                Icon(Icons.Filled.Star, contentDescription = null, modifier = Modifier.size(16.dp))
                            },
                            label = { Text(strings.filterFavs) }
                        )
                        if (state.availableBanks.size > 1) {
                            state.availableBanks.forEach { bank ->
                                val tag = MidiTables.bankLabel(bank)
                                FilterChip(
                                    selected = state.bankFilter == bank,
                                    onClick = { onBankFilterChange(if (state.bankFilter == bank) null else bank) },
                                    label = { Text("B$bank · $tag") }
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(4.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        TextButton(onClick = onSelectAll, modifier = Modifier.testTag("select_all_chip")) {
                            Text(strings.selAll)
                        }
                        TextButton(onClick = onSelectNone, modifier = Modifier.testTag("select_none_chip")) {
                            Text(strings.selNone)
                        }
                        TextButton(onClick = onSelectMelodic, modifier = Modifier.testTag("select_melodic_chip")) {
                            Text(strings.selMelodic)
                        }
                        if (state.presetSummaries.any { it.isFavorite }) {
                            TextButton(onClick = onSelectFavorites) {
                                Text(strings.filterFavs)
                            }
                        }
                    }

                    Spacer(Modifier.height(4.dp))
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 330.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                    ) {
                        items(filteredPresets, key = { it.preset.index }) { item ->
                            PresetRow(
                                summary = item,
                                checked = state.selectedPresetIndices.contains(item.preset.index),
                                isActive = state.activePreset?.index == item.preset.index,
                                strings = strings,
                                onToggle = { onTogglePreset(item.preset.index) },
                                onToggleFavorite = { onToggleFavorite(item.preset) },
                                onRenameFolder = { renameTarget = item },
                                onAudition = { onAuditionPreset(item.preset) }
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                        }
                    }
                }
            }

            // LIVE INTERACTIVE FOLDER STRUCTURE PREVIEW CARD
            item {
                val studio = LocalStudioColors.current
                StudioCard {
                    SectionHeader(
                        icon = Icons.Outlined.FolderCopy,
                        title = strings.folderStructureTitle,
                        trailing = {
                            Text(
                                text = strings.estSizeFmt(state.folderPreviews.size, state.estimatedOutputSizeLabel),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = strings.folderStructureHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FolderMode.entries.forEach { mode ->
                            val label = when (mode) {
                                FolderMode.PER_INSTRUMENT -> strings.folderModeInst
                                FolderMode.PER_SF2_MODULE -> strings.folderModeModule
                                FolderMode.PER_GM_CATEGORY -> strings.folderModeCat
                            }
                            FilterChip(
                                selected = state.options.folderMode == mode,
                                onClick = { onUpdateOptions { it.copy(folderMode = mode) } },
                                label = { Text(label) },
                                modifier = Modifier.testTag("folder_mode_${mode.name.lowercase()}")
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = strings.splitModeLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SplitMode.entries.forEach { mode ->
                            val label = when (mode) {
                                SplitMode.PRESET -> strings.splitPreset
                                SplitMode.SF2_MODULE -> strings.splitSf2Module
                                SplitMode.GM_XG_MODULE -> strings.splitGmXgModule
                            }
                            FilterChip(
                                selected = state.options.splitMode == mode,
                                onClick = { onUpdateOptions { it.copy(splitMode = mode) } },
                                label = { Text(label) },
                                modifier = Modifier.testTag("split_mode_${mode.name.lowercase()}")
                            )
                        }
                    }
                    if (state.options.format != ExportFormat.DWB) {
                        ToggleRow(
                            label = strings.wrapRootLabel,
                            checked = state.options.wrapInRootFolder,
                            onChange = { checked -> onUpdateOptions { it.copy(wrapInRootFolder = checked) } }
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = studio.consoleBg,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val zipTitle = when (state.options.format) {
                                ExportFormat.DWB -> "bank.dwb"
                                else -> "${state.sf2.fileName.replace(Regex("""\.(sf2|sf3|sfz|nki|iso|bin|img|zip)$""", RegexOption.IGNORE_CASE), "")}_${state.options.format.name}.zip"
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Outlined.FolderCopy,
                                        contentDescription = null,
                                        tint = studio.amberHighlight,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = zipTitle,
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = studio.amberHighlight
                                    )
                                }
                                Text(
                                    text = "~${state.estimatedOutputSizeLabel}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF9AA3B5)
                                )
                            }

                            val maxShown = 14
                            val shownFolders = if (showAllFolders) state.folderPreviews else state.folderPreviews.take(maxShown)
                            shownFolders.forEach { folder ->
                                val isExpanded = expandedFolders.contains(folder.folderPath) || state.folderPreviews.size <= 6
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            expandedFolders = if (expandedFolders.contains(folder.folderPath)) {
                                                expandedFolders - folder.folderPath
                                            } else {
                                                expandedFolders + folder.folderPath
                                            }
                                        }
                                        .padding(start = 8.dp, top = 3.dp, bottom = 3.dp, end = 4.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.Folder,
                                                contentDescription = null,
                                                tint = when {
                                                    folder.isDrum -> studio.loopHighlight
                                                    folder.isCustom -> Color(0xFF60A5FA)
                                                    else -> Color(0xFFFFB35C)
                                                },
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                text = folder.folderPath,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = Color(0xFFECEEF3),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Text(
                                            text = "${folder.zoneCount}z · ${ExportPlanner.formatBytes(folder.estimatedBytes)}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color(0xFF8B95A8)
                                        )
                                    }
                                    if (isExpanded) {
                                        folder.files.forEach { f ->
                                            Row(
                                                modifier = Modifier.padding(start = 20.dp, top = 2.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Outlined.InsertDriveFile,
                                                    contentDescription = null,
                                                    tint = Color(0xFF7D889D),
                                                    modifier = Modifier.size(12.dp)
                                                )
                                                Spacer(Modifier.width(5.dp))
                                                Text(
                                                    text = f,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = Color(0xFFB5BECE),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            if (state.folderPreviews.size > maxShown) {
                                TextButton(
                                    onClick = { showAllFolders = !showAllFolders },
                                    modifier = Modifier.testTag("toggle_all_folders_button")
                                ) {
                                    Text(
                                        text = if (showAllFolders) strings.showLessFoldersLabel
                                        else strings.moreFoldersFmt(state.folderPreviews.size - maxShown),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = studio.amberHighlight
                                    )
                                }
                            }
                            if (state.folderPreviews.isEmpty()) {
                                Text(
                                    text = strings.selectAtLeastOne,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF8B95A8)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Conversion Options Card
        item {
            StudioCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { optionsExpanded = !optionsExpanded }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SectionHeader(
                        icon = Icons.Outlined.Tune,
                        title = strings.optionsTitle,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = if (optionsExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                AnimatedVisibility(visible = optionsExpanded) {
                    Column(modifier = Modifier.padding(top = 10.dp)) {
                        Text(
                            text = strings.formatLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(6.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ExportFormat.entries.forEach { fmt ->
                                FilterChip(
                                    selected = state.options.format == fmt,
                                    onClick = { onUpdateOptions { it.copy(format = fmt) } },
                                    label = { Text(fmt.name) },
                                    modifier = Modifier.testTag("format_${fmt.name.lowercase()}")
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        ToggleRow(strings.mergeDrums, state.options.mergeDrums) { v ->
                            onUpdateOptions { it.copy(mergeDrums = v) }
                        }
                        ToggleRow(strings.gmNames, state.options.useGmNames) { v ->
                            onUpdateOptions { it.copy(useGmNames = v) }
                        }
                        ToggleRow(strings.skipEmpty, state.options.skipEmpty) { v ->
                            onUpdateOptions { it.copy(skipEmpty = v) }
                        }
                        ToggleRow(strings.includeReadme, state.options.includeReadme) { v ->
                            onUpdateOptions { it.copy(includeReadme = v) }
                        }
                        Spacer(Modifier.height(4.dp))
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.32f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                                ToggleRow(strings.fastModeLabel, state.options.fastMode) { v ->
                                    onUpdateOptions { it.copy(fastMode = v) }
                                }
                                Text(
                                    text = strings.fastModeHint,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(bottom = 4.dp)
                                )
                            }
                        }

                        InfoDivider()

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { dspExpanded = !dspExpanded }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = strings.dspAndNamesTitle,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Icon(
                                imageVector = if (dspExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        AnimatedVisibility(visible = dspExpanded) {
                            Column {
                                Text(
                                    text = "${strings.transposeLabel}: ${state.options.transpose} st",
                                    style = MaterialTheme.typography.labelMedium
                                )
                                Slider(
                                    value = state.options.transpose.toFloat(),
                                    onValueChange = { v -> onUpdateOptions { it.copy(transpose = v.roundToInt()) } },
                                    valueRange = -24f..24f
                                )
                                Text(
                                    text = "${strings.gainLabel}: ${String.format(Locale.US, "%+.1f", state.options.gainDb)} dB",
                                    style = MaterialTheme.typography.labelMedium
                                )
                                Slider(
                                    value = state.options.gainDb,
                                    onValueChange = { v ->
                                        val snapped = (v * 2f).roundToInt() / 2f
                                        onUpdateOptions { it.copy(gainDb = snapped) }
                                    },
                                    valueRange = -12f..12f
                                )
                                Text(
                                    text = "${strings.fadeLabel}: ${state.options.fadeMs} ms",
                                    style = MaterialTheme.typography.labelMedium
                                )
                                Slider(
                                    value = state.options.fadeMs.toFloat(),
                                    onValueChange = { v -> onUpdateOptions { it.copy(fadeMs = (v / 5f).roundToInt() * 5) } },
                                    valueRange = 0f..500f
                                )
                                ToggleRow(strings.normalize, state.options.normalize) { v ->
                                    onUpdateOptions { it.copy(normalize = v) }
                                }
                                ToggleRow(strings.trimSilence, state.options.trimSilence) { v ->
                                    onUpdateOptions { it.copy(trimSilence = v) }
                                }
                                ToggleRow(strings.toMono, state.options.toMono) { v ->
                                    onUpdateOptions { it.copy(toMono = v) }
                                }
                                ToggleRow(strings.reverse, state.options.reverse) { v ->
                                    onUpdateOptions { it.copy(reverse = v) }
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = strings.namePatternLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(6.dp))
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    NamePattern.entries.forEach { pat ->
                                        val label = when (pat) {
                                            NamePattern.BANK_PROG_NAME -> strings.patternBankProgName
                                            NamePattern.NAME -> strings.patternName
                                            NamePattern.PROG_NAME -> strings.patternProgName
                                            NamePattern.BANK_NAME -> strings.patternBankName
                                        }
                                        FilterChip(
                                            selected = state.options.namePattern == pat,
                                            onClick = { onUpdateOptions { it.copy(namePattern = pat) } },
                                            label = { Text(label) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Export Actions & Progress Bar
        item {
            StudioCard {
                val canExport = state.sf2 != null && state.selectedPresetIndices.isNotEmpty() && !state.isBusy
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onExportZip,
                        enabled = canExport,
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .testTag("export_zip_button"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    ) {
                        Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            when (state.options.format) {
                                ExportFormat.DWB -> strings.exportDwbBtn
                                ExportFormat.SF2 -> strings.exportSf2Btn
                                else -> strings.exportZipBtn
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (state.options.format != ExportFormat.DWB) {
                        OutlinedButton(
                            onClick = onExportFolders,
                            enabled = canExport,
                            modifier = Modifier
                                .weight(1f)
                                .height(50.dp)
                                .testTag("export_folder_button")
                        ) {
                            Icon(Icons.Outlined.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(strings.exportFolderBtn, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }

                if (state.isBusy) {
                    Spacer(Modifier.height(12.dp))
                    if (state.progressTotal > 0) {
                        LinearProgressIndicator(
                            progress = { (state.progressDone.toFloat() / state.progressTotal).coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(4.dp))
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(4.dp))
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = buildString {
                                if (state.progressTotal > 0) append("${state.progressDone} / ${state.progressTotal}")
                                if (state.busyDetail.isNotBlank()) {
                                    if (isNotEmpty()) append(" · ")
                                    append(state.busyDetail)
                                }
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        TextButton(
                            onClick = onCancelBusy,
                            modifier = Modifier.testTag("cancel_busy_button")
                        ) {
                            Text(strings.cancelLabel, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        onClick = onExportCsv,
                        enabled = state.sf2 != null && !state.isBusy,
                        modifier = Modifier.testTag("export_csv_button")
                    ) {
                        Icon(Icons.Outlined.TableChart, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.exportCsvBtn)
                    }
                    TextButton(onClick = onSaveSettingsJson) {
                        Icon(Icons.Outlined.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.saveSettingsBtn)
                    }
                    TextButton(onClick = onLoadSettingsJson) {
                        Icon(Icons.Outlined.SettingsBackupRestore, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.loadSettingsBtn)
                    }
                }
            }
        }

        item {
            LogConsole(
                title = strings.logTitle,
                clearLabel = strings.clearLog,
                logs = state.logs,
                onClear = onClearLogs
            )
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun PresetRow(
    summary: PresetSummary,
    checked: Boolean,
    isActive: Boolean,
    strings: UiStrings,
    onToggle: () -> Unit,
    onToggleFavorite: () -> Unit,
    onRenameFolder: () -> Unit,
    onAudition: () -> Unit
) {
    val studio = LocalStudioColors.current
    val bg = if (isActive) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f) else Color.Transparent
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(bg)
            .clickable(onClick = onAudition)
            .padding(start = 2.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = { onToggle() },
            colors = CheckboxDefaults.colors(checkedColor = MaterialTheme.colorScheme.primary)
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "${summary.preset.bank.toString().padStart(3, '0')}·${summary.preset.program.toString().padStart(3, '0')}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = summary.displayName,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
            Spacer(Modifier.height(2.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Folder,
                    contentDescription = null,
                    tint = if (summary.hasCustomFolder) Color(0xFF60A5FA) else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(12.dp)
                )
                Text(
                    text = "${summary.folderName}/",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (summary.hasCustomFolder) Color(0xFF60A5FA) else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "· ${summary.zoneCount}z",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (summary.isDrum) {
                    TypeBadge(strings.drumBadge, isDrum = true)
                }
            }
        }
        IconButton(
            onClick = onRenameFolder,
            modifier = Modifier.testTag("rename_folder_${summary.preset.index}")
        ) {
            Icon(
                imageVector = Icons.Outlined.DriveFileRenameOutline,
                contentDescription = strings.renameFolderTitle,
                tint = if (summary.hasCustomFolder) Color(0xFF60A5FA) else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(19.dp)
            )
        }
        IconButton(
            onClick = onToggleFavorite,
            modifier = Modifier.testTag("fav_${summary.preset.index}")
        ) {
            Icon(
                imageVector = if (summary.isFavorite) Icons.Filled.Star else Icons.Outlined.StarBorder,
                contentDescription = strings.filterFavs,
                tint = if (summary.isFavorite) studio.amberHighlight else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun SourceItemRow(
    item: SelectableSourceItem,
    strings: UiStrings,
    enabled: Boolean,
    onToggle: () -> Unit,
    onLoad: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onLoad)
            .padding(start = 2.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = item.selected,
            onCheckedChange = { onToggle() },
            enabled = enabled,
            colors = CheckboxDefaults.colors(checkedColor = MaterialTheme.colorScheme.primary)
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(5.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = item.format.badge,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
                Text(
                    text = item.displayName,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            val meta = buildString {
                val parent = item.relativePath.substringBeforeLast('/', "")
                if (parent.isNotEmpty()) append(parent)
                if (item.sizeBytes > 0L) {
                    if (isNotEmpty()) append(" · ")
                    append(ExportPlanner.formatBytes(item.sizeBytes))
                }
            }
            if (meta.isNotEmpty()) {
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        TextButton(
            onClick = onLoad,
            enabled = enabled,
            modifier = Modifier.testTag("load_source_${item.id}")
        ) {
            Text(strings.sourceLoadBtn)
        }
    }
}

@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        )
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
