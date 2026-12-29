package org.bodriodroid.clientdwp

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.FolderCopy
import androidx.compose.material.icons.filled.Piano
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Piano
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.bodriodroid.clientdwp.engine.AppLanguage
import org.bodriodroid.clientdwp.engine.ExportFormat
import org.bodriodroid.clientdwp.engine.sanitizeFileName
import androidx.compose.material3.TextButton
import org.bodriodroid.clientdwp.ui.AuditionScreen
import org.bodriodroid.clientdwp.ui.ConvertScreen
import org.bodriodroid.clientdwp.ui.GuideScreen
import org.bodriodroid.clientdwp.ui.InspectorScreen
import org.bodriodroid.clientdwp.ui.MainUiState
import org.bodriodroid.clientdwp.ui.MainViewModel
import org.bodriodroid.clientdwp.ui.StudioTab
import org.bodriodroid.clientdwp.ui.stringsFor
import org.bodriodroid.clientdwp.ui.theme.Sf2StudioTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val vm: MainViewModel = viewModel()
            val state by vm.state.collectAsStateWithLifecycle()

            Sf2StudioTheme(darkTheme = state.darkTheme) {
                ClientDwpApp(vm = vm, state = state)
            }
        }
    }
}

private data class NavItem(
    val tab: StudioTab,
    val label: String,
    val iconSelected: ImageVector,
    val iconUnselected: ImageVector
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ClientDwpApp(
    vm: MainViewModel,
    state: MainUiState
) {
    val strings = remember(state.language) { stringsFor(state.language) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.statusBanner) {
        val msg = state.statusBanner
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            vm.dismissBanner()
        }
    }

    BackHandler(enabled = state.activeTab != StudioTab.CONVERT) {
        vm.selectTab(StudioTab.CONVERT)
    }

    val pickSf2Launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) vm.loadSf2FromUri(uri) }

    val exportZipLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri -> if (uri != null) vm.exportToZipUri(uri) }

    val exportDwbLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri -> if (uri != null) vm.exportToZipUri(uri) }

    val exportFolderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri -> if (uri != null) vm.exportToFolderTreeUri(uri) }

    val exportCsvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri -> if (uri != null) vm.exportCsvToUri(uri) }

    val saveSettingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> if (uri != null) vm.exportSettingsJsonToUri(uri) }

    val loadSettingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) vm.importSettingsJsonFromUri(uri) }

    val pickMidiLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) vm.loadMidiFromUri(uri) }

    val pickDwpLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) vm.inspectDwpFromUri(uri) }

    val exportInspectorWavLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri -> if (uri != null) vm.exportInspectorZip(uri, asSfz = false) }

    val exportInspectorSfzLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri -> if (uri != null) vm.exportInspectorZip(uri, asSfz = true) }

    val grantSourceFolderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            try {
                vm.getApplication<android.app.Application>().contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
                // Provider may not support persistable permissions; transient session access still works
            }
            vm.setSourceFolderUri(uri)
        }
    }

    val exportBatchZipLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri -> if (uri != null) vm.exportBatchSourceItemsToZip(uri) }

    val navItems = remember(strings) {
        listOf(
            NavItem(StudioTab.CONVERT, strings.tabConvert, Icons.Filled.FolderCopy, Icons.Outlined.FolderCopy),
            NavItem(StudioTab.AUDITION, strings.tabAudition, Icons.Filled.Piano, Icons.Outlined.Piano),
            NavItem(StudioTab.INSPECT, strings.tabInspect, Icons.Filled.Search, Icons.Outlined.Search),
            NavItem(StudioTab.GUIDE, strings.tabGuide, Icons.Filled.Book, Icons.Outlined.Book)
        )
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 700.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    ),
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.GraphicEq,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = "Client",
                                        style = MaterialTheme.typography.headlineSmall,
                                        color = MaterialTheme.colorScheme.onBackground
                                    )
                                    Text(
                                        text = "DWP",
                                        style = MaterialTheme.typography.headlineSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    if (state.queue.isNotEmpty()) {
                                        Spacer(Modifier.width(8.dp))
                                        Badge(
                                            modifier = Modifier.clickable { vm.loadNextQueuedNow() }
                                        ) {
                                            Text(strings.queueLabel(state.queue.size))
                                        }
                                    }
                                }
                                Text(
                                    text = strings.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    },
                    actions = {
                        TextButton(
                            onClick = {
                                val next = when (state.language) {
                                    AppLanguage.ES -> AppLanguage.EN
                                    AppLanguage.EN -> AppLanguage.PT
                                    AppLanguage.PT -> AppLanguage.ES
                                }
                                vm.setLanguage(next)
                            },
                            modifier = Modifier.testTag("lang_cycle_button")
                        ) {
                            Text(
                                text = state.language.code.uppercase(),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        IconButton(
                            onClick = { vm.toggleTheme() },
                            modifier = Modifier.testTag("theme_toggle_button")
                        ) {
                            Icon(
                                imageVector = if (state.darkTheme) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                                contentDescription = if (state.darkTheme) strings.themeToggleLight else strings.themeToggleDark,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                )
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(
                        windowInsets = WindowInsets.navigationBars,
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        navItems.forEach { item ->
                            val selected = state.activeTab == item.tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { vm.selectTab(item.tab) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) item.iconSelected else item.iconUnselected,
                                        contentDescription = item.label
                                    )
                                },
                                label = {
                                    Text(
                                        item.label,
                                        maxLines = 1,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                                    )
                                },
                                modifier = Modifier.testTag("nav_${item.tab.name.lowercase()}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .fillMaxHeight()
                            .windowInsetsPadding(WindowInsets.navigationBars)
                    ) {
                        Spacer(Modifier.weight(1f))
                        navItems.forEach { item ->
                            val selected = state.activeTab == item.tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { vm.selectTab(item.tab) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) item.iconSelected else item.iconUnselected,
                                        contentDescription = item.label
                                    )
                                },
                                label = { Text(item.label) }
                            )
                        }
                        Spacer(Modifier.weight(1f))
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.TopCenter
                ) {
                    val contentModifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 760.dp)

                    when (state.activeTab) {
                        StudioTab.CONVERT -> ConvertScreen(
                            state = state,
                            strings = strings,
                            onPickSf2 = { pickSf2Launcher.launch(arrayOf("*/*")) },
                            onGenerateDemo = { vm.loadDemoSf2() },
                            onSearchChange = { vm.setSearchQuery(it) },
                            onFilterChange = { vm.setPresetFilter(it) },
                            onBankFilterChange = { vm.setBankFilter(it) },
                            onTogglePreset = { vm.togglePresetSelected(it) },
                            onToggleFavorite = { vm.toggleFavorite(it) },
                            onSetCustomFolder = { idx, name -> vm.setCustomFolder(idx, name) },
                            onSelectAll = { vm.selectAllVisible() },
                            onSelectNone = { vm.selectNone() },
                            onSelectMelodic = { vm.selectMelodicOnly() },
                            onSelectFavorites = { vm.selectFavoritesOnly() },
                            onAuditionPreset = { vm.selectPresetForAudition(it, switchToTab = true) },
                            onUpdateOptions = { vm.updateOptions(it) },
                            onExportZip = {
                                val fn = vm.suggestedExportFileName()
                                if (state.options.format == ExportFormat.DWB) {
                                    exportDwbLauncher.launch(fn)
                                } else {
                                    exportZipLauncher.launch(fn)
                                }
                            },
                            onExportFolders = { exportFolderLauncher.launch(null) },
                            onExportCsv = {
                                val base = state.sf2?.fileName?.replace(Regex("""\.(sf2|sf3|sfz|nki|iso|bin|img|zip)$""", RegexOption.IGNORE_CASE), "") ?: "presets"
                                exportCsvLauncher.launch("${sanitizeFileName(base)}_presets.csv")
                            },
                            onSaveSettingsJson = { saveSettingsLauncher.launch("clientdwp-ajustes.json") },
                            onLoadSettingsJson = { loadSettingsLauncher.launch(arrayOf("application/json", "*/*")) },
                            onClearLogs = { vm.clearLogs() },
                            onCancelBusy = { vm.cancelBusyOperation() },
                            onGrantSourceFolder = { grantSourceFolderLauncher.launch(null) },
                            onClearSourceFolder = { vm.clearSourceFolder() },
                            onSourceSearchChange = { vm.setSourceSearchQuery(it) },
                            onToggleSourceItem = { vm.toggleSourceItem(it) },
                            onSelectAllSourceItems = { vm.selectAllSourceItems() },
                            onSelectNoSourceItems = { vm.selectNoSourceItems() },
                            onLoadSourceItem = { vm.loadSelectedSourceItem(it) },
                            onBatchExportSourceZip = { exportBatchZipLauncher.launch(vm.suggestedBatchZipFileName()) },
                            onCloseSourceSelector = { vm.closeSourceSelector() },
                            modifier = contentModifier
                        )

                        StudioTab.AUDITION -> AuditionScreen(
                            state = state,
                            strings = strings,
                            onStepPreset = { vm.stepAuditionPreset(it) },
                            onPlayNote = { vm.playNote(it) },
                            onOctaveChange = { vm.setOctave(it) },
                            onVelocityChange = { vm.setVelocity(it) },
                            onVolumeChange = { vm.setVolume(it) },
                            onStopAll = { vm.stopAllAudio() },
                            onPlayScale = { vm.playScale() },
                            onPlayChord = { vm.playChord() },
                            onPlayArp = { vm.playArpeggio() },
                            onLoadMidi = { pickMidiLauncher.launch(arrayOf("audio/midi", "audio/x-midi", "*/*")) },
                            onPlayMidi = { vm.playMidi() },
                            onStopMidi = { vm.stopMidi() },
                            modifier = contentModifier
                        )

                        StudioTab.INSPECT -> InspectorScreen(
                            state = state,
                            strings = strings,
                            onPickDwp = { pickDwpLauncher.launch(arrayOf("*/*")) },
                            onExtractWav = {
                                val name = sanitizeFileName(state.dwpInspection?.instrumentName ?: "dwp")
                                exportInspectorWavLauncher.launch("${name}_WAV.zip")
                            },
                            onConvertSfz = {
                                val name = sanitizeFileName(state.dwpInspection?.instrumentName ?: "dwp")
                                exportInspectorSfzLauncher.launch("${name}_SFZ.zip")
                            },
                            onClearLogs = { vm.clearLogs() },
                            modifier = contentModifier
                        )

                        StudioTab.GUIDE -> GuideScreen(
                            state = state,
                            strings = strings,
                            onLanguageChange = { vm.setLanguage(it) },
                            modifier = contentModifier
                        )
                    }
                }
            }
        }
    }
}
