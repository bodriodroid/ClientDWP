package org.bodriodroid.clientdwp.ui

import android.app.Application
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import org.bodriodroid.clientdwp.data.SettingsStore
import org.bodriodroid.clientdwp.engine.AkaiIsoParser
import org.bodriodroid.clientdwp.engine.AppLanguage
import org.bodriodroid.clientdwp.engine.ConversionOptions
import org.bodriodroid.clientdwp.engine.DwpInspectionResult
import org.bodriodroid.clientdwp.engine.DwpWriter
import org.bodriodroid.clientdwp.engine.ExportFormat
import org.bodriodroid.clientdwp.engine.ExportPlanner
import org.bodriodroid.clientdwp.engine.FolderMode
import org.bodriodroid.clientdwp.engine.SplitMode
import org.bodriodroid.clientdwp.engine.FolderPreview
import org.bodriodroid.clientdwp.engine.MidiFileInfo
import org.bodriodroid.clientdwp.engine.MidiParser
import org.bodriodroid.clientdwp.engine.MidiTables
import org.bodriodroid.clientdwp.engine.MultiFormatImporter
import org.bodriodroid.clientdwp.engine.NamePattern
import org.bodriodroid.clientdwp.engine.NkiParser
import org.bodriodroid.clientdwp.engine.PresetFilter
import org.bodriodroid.clientdwp.engine.PresetSummary
import org.bodriodroid.clientdwp.engine.QueuedSf2
import org.bodriodroid.clientdwp.engine.SafTreeResolver
import org.bodriodroid.clientdwp.engine.SelectableSourceItem
import org.bodriodroid.clientdwp.engine.Sf2Data
import org.bodriodroid.clientdwp.engine.Sf2Parser
import org.bodriodroid.clientdwp.engine.Sf2Preset
import org.bodriodroid.clientdwp.engine.Sf2Zone
import org.bodriodroid.clientdwp.engine.Sf3Decoder
import org.bodriodroid.clientdwp.engine.SfzParser
import org.bodriodroid.clientdwp.engine.SourceFormat
import org.bodriodroid.clientdwp.engine.SynthAudioEngine
import org.bodriodroid.clientdwp.engine.WaveformPreview
import org.bodriodroid.clientdwp.engine.sanitizeFileName
import org.bodriodroid.clientdwp.engine.sanitizeFolderName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.CancellationException

enum class StudioTab { CONVERT, AUDITION, INSPECT, GUIDE }

data class MainUiState(
    val activeTab: StudioTab = StudioTab.CONVERT,
    val darkTheme: Boolean = true,
    val language: AppLanguage = AppLanguage.ES,
    val options: ConversionOptions = ConversionOptions(),
    val sf2: Sf2Data? = null,
    val sf2SizeLabel: String = "",
    val presets: List<Sf2Preset> = emptyList(),
    val presetSummaries: List<PresetSummary> = emptyList(),
    val availableBanks: List<Int> = emptyList(),
    val selectedPresetIndices: Set<Int> = emptySet(),
    val favoriteKeys: Set<String> = emptySet(),
    val customFolders: Map<Int, String> = emptyMap(),
    val presetFilter: PresetFilter = PresetFilter.ALL,
    val bankFilter: Int? = null,
    val searchQuery: String = "",
    val folderPreviews: List<FolderPreview> = emptyList(),
    val estimatedOutputBytes: Long = 0L,
    val estimatedOutputSizeLabel: String = "0 KB",
    val activePreset: Sf2Preset? = null,
    val activeZones: List<Sf2Zone> = emptyList(),
    val activePresetName: String = "",
    val activePresetFolder: String = "",
    val activePresetIsDrum: Boolean = false,
    val octave: Int = 4,
    val velocity: Int = 100,
    val volume: Float = 0.8f,
    val lastPlayedMidi: Int? = null,
    val highlightedKeys: Set<Int> = emptySet(),
    val waveform: WaveformPreview? = null,
    val midiInfo: MidiFileInfo? = null,
    val midiPlaying: Boolean = false,
    val dwpInspection: DwpInspectionResult? = null,
    val queue: List<QueuedSf2> = emptyList(),
    val isBusy: Boolean = false,
    val isHeavySf2: Boolean = false,
    val busyDetail: String = "",
    val progressDone: Int = 0,
    val progressTotal: Int = 0,
    val logs: List<String> = listOf("ClientDWP listo. Carga SF2, SF3, SFZ, NKI, ISO o ZIP, o genera el SF2 demo."),
    val statusBanner: String? = null,
    // Multi-format container & SAF folder access
    val sourceFolderUri: String? = null,
    val sourceFolderName: String? = null,
    val sourceContainerKind: SourceFormat? = null,
    val sourceContainerName: String? = null,
    val sourceItems: List<SelectableSourceItem> = emptyList(),
    val sourceSearchQuery: String = ""
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsStore = SettingsStore(application)
    private val synth = SynthAudioEngine()

    private val _state = MutableStateFlow(MainUiState())
    val state: StateFlow<MainUiState> = _state.asStateFlow()

    private var zonesCache: Map<Int, List<Sf2Zone>> = emptyMap()
    private var moduleNamesCache: Map<Int, String> = emptyMap()
    private var activeSf2CacheFile: File? = null
    private var activeZipFile: File? = null
    private var activeIsoFile: File? = null
    private var activeAkaiIndex: AkaiIsoParser.DiscIndex? = null
    private var activeSafResolver: SafTreeResolver? = null
    private var highlightClearJob: Job? = null
    private var activeJob: Job? = null
    @Volatile private var cancelRequested = false

    init {
        viewModelScope.launch {
            settingsStore.settings.collect { persisted ->
                _state.update { s ->
                    val updated = s.copy(
                        darkTheme = persisted.darkTheme,
                        language = persisted.language,
                        options = persisted.options,
                        favoriteKeys = persisted.favoriteKeys
                    )
                    recomputeDerived(updated)
                }
            }
        }
    }

    override fun onCleared() {
        activeJob?.cancel()
        _state.value.sf2?.close()
        activeSf2CacheFile?.delete()
        activeSf2CacheFile = null
        activeZipFile?.delete()
        activeZipFile = null
        activeIsoFile?.delete()
        activeIsoFile = null
        synth.release()
        super.onCleared()
    }

    fun cancelBusyOperation() {
        cancelRequested = true
        activeJob?.cancel()
        appendLog("Operación cancelada por el usuario.")
        _state.update { it.copy(busyDetail = stringsFor(it.language).cancellingLabel) }
    }

    private fun favKey(sf2Name: String, p: Sf2Preset): String = "$sf2Name|${p.bank}|${p.program}"

    fun selectTab(tab: StudioTab) {
        _state.update { it.copy(activeTab = tab) }
    }

    fun toggleTheme() {
        val next = !_state.value.darkTheme
        _state.update { it.copy(darkTheme = next) }
        viewModelScope.launch { settingsStore.saveTheme(next) }
    }

    fun setLanguage(lang: AppLanguage) {
        _state.update { it.copy(language = lang) }
        appendLog("Idioma: ${lang.label}")
        viewModelScope.launch { settingsStore.saveLanguage(lang) }
    }

    fun updateOptions(transform: (ConversionOptions) -> ConversionOptions) {
        val next = transform(_state.value.options)
        _state.update { s -> recomputeDerived(s.copy(options = next)) }
        viewModelScope.launch { settingsStore.saveOptions(next) }
    }

    fun setSearchQuery(query: String) {
        _state.update { it.copy(searchQuery = query) }
    }

    fun setPresetFilter(filter: PresetFilter) {
        _state.update { it.copy(presetFilter = filter) }
    }

    fun setBankFilter(bank: Int?) {
        _state.update { it.copy(bankFilter = bank) }
    }

    fun toggleFavorite(preset: Sf2Preset) {
        val sf = _state.value.sf2 ?: return
        val key = favKey(sf.fileName, preset)
        val next = if (_state.value.favoriteKeys.contains(key)) {
            _state.value.favoriteKeys - key
        } else {
            _state.value.favoriteKeys + key
        }
        _state.update { s -> recomputeDerived(s.copy(favoriteKeys = next)) }
        viewModelScope.launch { settingsStore.saveFavorites(next) }
    }

    fun setCustomFolder(presetIndex: Int, folderName: String?) {
        val cleaned = folderName?.trim().orEmpty()
        _state.update { s ->
            val nextMap = if (cleaned.isEmpty()) {
                s.customFolders - presetIndex
            } else {
                s.customFolders + (presetIndex to sanitizeFolderName(cleaned, "Instrument"))
            }
            recomputeDerived(s.copy(customFolders = nextMap))
        }
        if (cleaned.isEmpty()) {
            appendLog("Carpeta restaurada a automático.")
        } else {
            appendLog("Carpeta personalizada: ${sanitizeFolderName(cleaned, "Instrument")}/")
        }
    }

    fun togglePresetSelected(presetIndex: Int) {
        _state.update { s ->
            val nextSel = if (s.selectedPresetIndices.contains(presetIndex)) {
                s.selectedPresetIndices - presetIndex
            } else {
                s.selectedPresetIndices + presetIndex
            }
            recomputePreviews(s.copy(selectedPresetIndices = nextSel))
        }
    }

    fun selectAllVisible() {
        _state.update { s ->
            val visible = filteredSummaries(s)
            recomputePreviews(s.copy(selectedPresetIndices = s.selectedPresetIndices + visible.map { it.preset.index }))
        }
    }

    fun selectNone() {
        _state.update { s -> recomputePreviews(s.copy(selectedPresetIndices = emptySet())) }
    }

    fun selectMelodicOnly() {
        _state.update { s ->
            val melodic = s.presetSummaries.filter { !it.isDrum }.map { it.preset.index }.toSet()
            recomputePreviews(s.copy(selectedPresetIndices = melodic))
        }
    }

    fun selectFavoritesOnly() {
        _state.update { s ->
            val favs = s.presetSummaries.filter { it.isFavorite }.map { it.preset.index }.toSet()
            recomputePreviews(s.copy(selectedPresetIndices = favs))
        }
    }

    fun clearLogs() {
        _state.update { it.copy(logs = emptyList()) }
    }

    fun dismissBanner() {
        _state.update { it.copy(statusBanner = null) }
    }

    private fun appendLog(line: String) {
        _state.update { s ->
            val trimmed = (s.logs + line).takeLast(200)
            s.copy(logs = trimmed)
        }
    }

    fun loadDemoSf2() {
        cancelRequested = false
        activeJob = viewModelScope.launch {
            _state.update { it.copy(isBusy = true, busyDetail = "") }
            try {
                val sf = withContext(Dispatchers.Default) { Sf2Parser.makeDemoSf2() }
                applyLoadedSf2(sf)
                appendLog("SF2 demo generado (${sf.sizeBytes / 1024L} KB): Piano, Strings, Bass y batería.")
            } catch (e: Exception) {
                appendLog("ERROR demo: ${e.message}")
            } finally {
                _state.update { it.copy(isBusy = false, busyDetail = "", progressDone = 0, progressTotal = 0) }
            }
        }
    }

    fun loadSf2FromUri(uri: Uri) {
        val ctx = getApplication<Application>()
        val name = queryFileName(ctx, uri) ?: "soundfont.sf2"
        val fmt = MultiFormatImporter.detectFormat(name) ?: SourceFormat.SF2
        when (fmt) {
            SourceFormat.ZIP -> {
                openZipContainer(uri, name)
                return
            }
            SourceFormat.AKAI_ISO -> {
                openAkaiIsoContainer(uri, name)
                return
            }
            SourceFormat.SFZ -> {
                openStandaloneSfz(uri, name)
                return
            }
            SourceFormat.NKI -> {
                openStandaloneNki(uri, name)
                return
            }
            SourceFormat.SF3 -> {
                loadSf3Immediate(uri, name)
                return
            }
            SourceFormat.SF2 -> {
                val currentSf = _state.value.sf2
                if (currentSf != null && !_state.value.isBusy &&
                    !name.equals(currentSf.fileName, ignoreCase = true)
                ) {
                    _state.update { s ->
                        s.copy(
                            queue = s.queue + QueuedSf2(name, uri.toString()),
                            statusBanner = "En cola: $name (toca la insignia para cargar ya)"
                        )
                    }
                    appendLog("En cola: $name (${_state.value.queue.size} en espera)")
                    return
                }
                loadSf2Immediate(uri, name)
            }
        }
    }

    fun loadNextQueuedNow() {
        advanceQueueIfAny()
    }

    // --- Multi-format containers & SAF folder access ---

    fun setSourceSearchQuery(query: String) {
        _state.update { it.copy(sourceSearchQuery = query) }
    }

    fun toggleSourceItem(id: String) {
        _state.update { s ->
            s.copy(sourceItems = s.sourceItems.map { if (it.id == id) it.copy(selected = !it.selected) else it })
        }
    }

    fun selectAllSourceItems() {
        _state.update { s ->
            val q = s.sourceSearchQuery.trim().lowercase(Locale.getDefault())
            s.copy(sourceItems = s.sourceItems.map { item ->
                if (q.isEmpty() || item.displayName.lowercase(Locale.getDefault()).contains(q) ||
                    item.relativePath.lowercase(Locale.getDefault()).contains(q)
                ) item.copy(selected = true) else item
            })
        }
    }

    fun selectNoSourceItems() {
        _state.update { s ->
            s.copy(sourceItems = s.sourceItems.map { it.copy(selected = false) })
        }
    }

    fun closeSourceSelector() {
        _state.update { it.copy(sourceItems = emptyList(), sourceContainerKind = null, sourceContainerName = null, sourceSearchQuery = "") }
    }

    fun setSourceFolderUri(uri: Uri) {
        val ctx = getApplication<Application>()
        val docId = try { DocumentsContract.getTreeDocumentId(uri) } catch (_: Exception) { uri.lastPathSegment.orEmpty() }
        val folderName = docId.substringAfter(':').substringAfterLast('/').ifBlank { "Carpeta" }
        cancelRequested = false
        activeJob = viewModelScope.launch {
            _state.update { it.copy(isBusy = true, busyDetail = folderName) }
            try {
                val (resolver, items) = withContext(Dispatchers.IO) {
                    val r = SafTreeResolver(ctx, uri)
                    r to MultiFormatImporter.scanSafFolder(r)
                }
                activeSafResolver = resolver
                _state.update {
                    it.copy(
                        sourceFolderUri = uri.toString(),
                        sourceFolderName = folderName,
                        sourceContainerKind = null,
                        sourceContainerName = folderName,
                        sourceItems = items,
                        sourceSearchQuery = "",
                        statusBanner = if (items.isNotEmpty()) {
                            "Carpeta '$folderName': ${items.size} archivo(s) convertible(s)."
                        } else {
                            "Carpeta '$folderName' vinculada (sin SFZ/NKI/SF2 en la raíz)."
                        }
                    )
                }
                appendLog("Carpeta concedida: $folderName (${items.size} archivo(s) detectado(s)).")
            } catch (e: Exception) {
                appendLog("ERROR carpeta: ${e.message}")
                _state.update { it.copy(statusBanner = "Error leyendo carpeta: ${e.message}") }
            } finally {
                _state.update { it.copy(isBusy = false, busyDetail = "") }
            }
        }
    }

    fun clearSourceFolder() {
        val wasFolder = _state.value.sourceContainerKind == null
        activeSafResolver = null
        _state.update {
            it.copy(
                sourceFolderUri = null,
                sourceFolderName = null,
                sourceItems = if (wasFolder) emptyList() else it.sourceItems,
                sourceContainerName = if (wasFolder) null else it.sourceContainerName
            )
        }
        appendLog("Permiso de carpeta SFZ/NKI desvinculado.")
    }

    private fun openZipContainer(uri: Uri, name: String) {
        cancelRequested = false
        activeJob = viewModelScope.launch {
            _state.update { it.copy(isBusy = true, busyDetail = name, progressDone = 0, progressTotal = 0) }
            try {
                val (zipFile, items) = withContext(Dispatchers.IO) {
                    val ctx = getApplication<Application>()
                    val target = File(ctx.cacheDir, "active_pack_${System.currentTimeMillis()}.zip")
                    copyUriToFile(ctx, uri, target, name)
                    val found = MultiFormatImporter.scanZip(target)
                    target to found
                }
                activeZipFile?.delete()
                activeZipFile = zipFile
                _state.update {
                    it.copy(
                        sourceContainerKind = SourceFormat.ZIP,
                        sourceContainerName = name,
                        sourceItems = items,
                        sourceSearchQuery = "",
                        statusBanner = if (items.isNotEmpty()) {
                            "ZIP abierto: ${items.size} archivo(s) listo(s) para seleccionar."
                        } else {
                            "Este ZIP no contiene .sf2, .sf3, .sfz ni .nki."
                        }
                    )
                }
                appendLog("ZIP escaneado: $name (${items.size} archivo(s) convertible(s)).")
            } catch (_: CancellationException) {
                _state.update { it.copy(statusBanner = "Carga cancelada") }
            } catch (e: Exception) {
                appendLog("ERROR ZIP: ${e.message}")
                _state.update { it.copy(statusBanner = "Error ZIP: ${e.message}") }
            } finally {
                _state.update { it.copy(isBusy = false, busyDetail = "", progressDone = 0, progressTotal = 0) }
            }
        }
    }

    private fun openAkaiIsoContainer(uri: Uri, name: String) {
        cancelRequested = false
        activeJob = viewModelScope.launch {
            _state.update { it.copy(isBusy = true, busyDetail = name, progressDone = 0, progressTotal = 0) }
            try {
                val (isoFile, idx, items) = withContext(Dispatchers.IO) {
                    val ctx = getApplication<Application>()
                    val target = File(ctx.cacheDir, "active_iso_${System.currentTimeMillis()}.iso")
                    copyUriToFile(ctx, uri, target, name)
                    val disc = AkaiIsoParser.indexDisc(target)
                    Triple(target, disc, MultiFormatImporter.itemsFromAkaiIndex(disc))
                }
                activeIsoFile?.delete()
                activeIsoFile = isoFile
                activeAkaiIndex = idx
                appendLog(
                    "Akai ISO: ${idx.partitionCount} particiones, ${idx.volumes.size} vol, " +
                        "${idx.programs.size} programas, ${idx.samples.size} samples " +
                        "(${ExportPlanner.formatBytes(idx.totalSampleBytes)} de audio en el disco). " +
                        "La conversión incluye solo los programas seleccionados."
                )
                if (items.isNotEmpty()) {
                    _state.update {
                        it.copy(
                            sourceContainerKind = SourceFormat.AKAI_ISO,
                            sourceContainerName = name,
                            sourceItems = items,
                            sourceSearchQuery = "",
                            statusBanner = "ISO Akai: ${items.size} programa(s) encontrado(s)."
                        )
                    }
                } else {
                    val sf = withContext(Dispatchers.IO) {
                        AkaiIsoParser.loadProgramsAsSf2(isoFile, idx, null, name) { cancelRequested }
                    }
                    applyLoadedSf2(sf)
                }
            } catch (_: CancellationException) {
                _state.update { it.copy(statusBanner = "Carga cancelada") }
            } catch (e: Exception) {
                appendLog("ERROR ISO Akai: ${e.message}")
                _state.update { it.copy(statusBanner = "Error ISO: ${e.message}") }
            } finally {
                _state.update { it.copy(isBusy = false, busyDetail = "", progressDone = 0, progressTotal = 0) }
            }
        }
    }

    private fun openStandaloneSfz(uri: Uri, name: String) {
        val resolver = activeSafResolver
        if (resolver == null) {
            val msg = "Primero pulsa 'Carpeta SFZ / NKI' y otorga permiso a la carpeta con los samples."
            appendLog(msg)
            _state.update { it.copy(statusBanner = msg) }
            return
        }
        cancelRequested = false
        activeJob = viewModelScope.launch {
            _state.update { it.copy(isBusy = true, busyDetail = name) }
            try {
                val sf = withContext(Dispatchers.IO) {
                    val matched = resolver.listFiles().firstOrNull {
                        it.substringAfterLast('/').equals(name, ignoreCase = true)
                    }
                    if (matched != null) {
                        SfzParser.loadSfzAsSf2(matched, resolver, name.substringBeforeLast('.')) { cancelRequested || !isActive }
                    } else {
                        val text = String(readUriBytes(getApplication(), uri), Charsets.UTF_8)
                        val tmpDir = File(getApplication<Application>().cacheDir, "sfz_inline").apply { mkdirs() }
                        val tmpSfz = File(tmpDir, name).apply { writeText(text, Charsets.UTF_8) }
                        try {
                            SfzParser.loadSfzAsSf2(
                                sfzRelativePath = tmpSfz.name,
                                resolver = object : org.bodriodroid.clientdwp.engine.SampleFileResolver {
                                    override fun listFiles() = resolver.listFiles()
                                    override fun openStream(relativePath: String) =
                                        if (relativePath.equals(tmpSfz.name, true)) tmpSfz.inputStream()
                                        else resolver.openStream(relativePath)
                                },
                                displayName = name.substringBeforeLast('.'),
                                isCancelled = { cancelRequested || !isActive }
                            )
                        } finally {
                            tmpSfz.delete()
                        }
                    }
                }
                applyLoadedSf2(sf)
            } catch (_: CancellationException) {
                _state.update { it.copy(statusBanner = "Carga cancelada") }
            } catch (e: Exception) {
                appendLog("ERROR SFZ: ${e.message}")
                _state.update { it.copy(statusBanner = "Error SFZ: ${e.message}") }
            } finally {
                _state.update { it.copy(isBusy = false, busyDetail = "") }
            }
        }
    }

    private fun openStandaloneNki(uri: Uri, name: String) {
        cancelRequested = false
        activeJob = viewModelScope.launch {
            _state.update { it.copy(isBusy = true, busyDetail = name) }
            try {
                val bytes = withContext(Dispatchers.IO) { readUriBytes(getApplication(), uri) }
                val det = NkiParser.detect(bytes)
                if (det is NkiParser.FormatDetection.UnsupportedModern) {
                    appendLog("NKI ($name): ${det.reason}")
                    _state.update { it.copy(statusBanner = det.reason) }
                    return@launch
                }
                val resolver = activeSafResolver
                if (resolver == null) {
                    val msg = "NKI legible detectado. Pulsa 'Carpeta SFZ / NKI' para dar permiso a la carpeta de sus WAV."
                    appendLog(msg)
                    _state.update { it.copy(statusBanner = msg) }
                    return@launch
                }
                val sf = withContext(Dispatchers.IO) {
                    NkiParser.loadNkiAsSf2(bytes, name, resolver) { cancelRequested || !isActive }
                }
                applyLoadedSf2(sf)
            } catch (_: CancellationException) {
                _state.update { it.copy(statusBanner = "Carga cancelada") }
            } catch (e: Exception) {
                appendLog("ERROR NKI: ${e.message}")
                _state.update { it.copy(statusBanner = "Error NKI: ${e.message}") }
            } finally {
                _state.update { it.copy(isBusy = false, busyDetail = "") }
            }
        }
    }

    private fun loadSf3Immediate(uri: Uri, name: String) {
        cancelRequested = false
        activeJob = viewModelScope.launch {
            _state.update { it.copy(isBusy = true, busyDetail = name, progressDone = 0, progressTotal = 0) }
            try {
                val sf = withContext(Dispatchers.IO) {
                    val ctx = getApplication<Application>()
                    val tmpSf3 = File(ctx.cacheDir, "active_sf3_${System.currentTimeMillis()}.sf3")
                    copyUriToFile(ctx, uri, tmpSf3, name)
                    try {
                        Sf3Decoder.decodeSf3File(
                            sf3File = tmpSf3,
                            displayName = name,
                            tempDir = ctx.cacheDir,
                            isCancelled = { cancelRequested || !isActive }
                        ) { done, total ->
                            val detail = stringsFor(_state.value.language).decodingSf3Fmt(done, total)
                            _state.update { st -> st.copy(progressDone = done, progressTotal = total, busyDetail = detail) }
                        }
                    } finally {
                        tmpSf3.delete()
                    }
                }
                applyLoadedSf2(sf)
                appendLog("SF3 decodificado (Ogg Vorbis → PCM16) correctamente.")
            } catch (_: CancellationException) {
                _state.update { it.copy(statusBanner = "Carga cancelada") }
            } catch (e: Exception) {
                appendLog("ERROR SF3: ${e.message}")
                _state.update { it.copy(statusBanner = "Error SF3: ${e.message}") }
            } finally {
                _state.update { it.copy(isBusy = false, busyDetail = "", progressDone = 0, progressTotal = 0) }
            }
        }
    }

    fun loadSelectedSourceItem(item: SelectableSourceItem) {
        val kind = _state.value.sourceContainerKind
        cancelRequested = false
        activeJob = viewModelScope.launch {
            _state.update { it.copy(isBusy = true, busyDetail = item.displayName, progressDone = 0, progressTotal = 0) }
            try {
                val (sf, backing) = withContext(Dispatchers.IO) {
                    val tmpDir = getApplication<Application>().cacheDir
                    when (kind) {
                        SourceFormat.ZIP -> {
                            val zf = activeZipFile ?: throw IllegalStateException("El archivo ZIP ya no está disponible")
                            MultiFormatImporter.loadItemFromZip(zf, item, tmpDir, { cancelRequested || !isActive }) { d, t ->
                                val detail = stringsFor(_state.value.language).decodingSf3Fmt(d, t)
                                _state.update { st -> st.copy(progressDone = d, progressTotal = t, busyDetail = detail) }
                            }
                        }
                        SourceFormat.AKAI_ISO -> {
                            val iso = activeIsoFile ?: throw IllegalStateException("El archivo ISO ya no está disponible")
                            val idx = activeAkaiIndex ?: throw IllegalStateException("Índice Akai no disponible")
                            AkaiIsoParser.loadProgramsAsSf2(iso, idx, setOf(item.isoProgramIndex), item.displayName) {
                                cancelRequested || !isActive
                            } to null
                        }
                        else -> {
                            val resolver = activeSafResolver ?: throw IllegalStateException("Concede permiso a la carpeta primero")
                            MultiFormatImporter.loadItemFromSaf(resolver, item, tmpDir, { cancelRequested || !isActive }) { d, t ->
                                val detail = stringsFor(_state.value.language).decodingSf3Fmt(d, t)
                                _state.update { st -> st.copy(progressDone = d, progressTotal = t, busyDetail = detail) }
                            }
                        }
                    }
                }
                applyLoadedSf2(sf, backing)
            } catch (_: CancellationException) {
                _state.update { it.copy(statusBanner = "Carga cancelada") }
            } catch (e: Exception) {
                appendLog("ERROR cargando ${item.displayName}: ${e.message}")
                _state.update { it.copy(statusBanner = "Error: ${e.message}") }
            } finally {
                _state.update { it.copy(isBusy = false, busyDetail = "", progressDone = 0, progressTotal = 0) }
            }
        }
    }

    fun suggestedBatchZipFileName(): String {
        val raw = _state.value.sourceContainerName ?: "batch"
        val base = sanitizeFileName(raw.replace(Regex("""\.(sf2|sf3|sfz|nki|iso|bin|img|zip)$""", RegexOption.IGNORE_CASE), ""), "batch")
        return "${base}_${_state.value.options.format.name}_batch.zip"
    }

    fun exportBatchSourceItemsToZip(uri: Uri) {
        val s = _state.value
        val selected = s.sourceItems.filter { it.selected }
        if (selected.isEmpty()) {
            _state.update { it.copy(statusBanner = stringsFor(it.language).selectAtLeastOne) }
            return
        }
        val kind = s.sourceContainerKind
        cancelRequested = false
        activeJob = viewModelScope.launch {
            _state.update { it.copy(isBusy = true, busyDetail = "", progressDone = 0, progressTotal = selected.size) }
            try {
                val count = withContext(Dispatchers.IO) {
                    val tmpDir = getApplication<Application>().cacheDir
                    val loader: (SelectableSourceItem) -> Pair<Sf2Data, File?> = { item ->
                        when (kind) {
                            SourceFormat.ZIP -> {
                                val zf = activeZipFile ?: throw IllegalStateException("ZIP no disponible")
                                MultiFormatImporter.loadItemFromZip(zf, item, tmpDir, { cancelRequested || !isActive })
                            }
                            SourceFormat.AKAI_ISO -> {
                                val iso = activeIsoFile ?: throw IllegalStateException("ISO no disponible")
                                val idx = activeAkaiIndex ?: throw IllegalStateException("Índice Akai no disponible")
                                AkaiIsoParser.loadProgramsAsSf2(iso, idx, setOf(item.isoProgramIndex), item.displayName) {
                                    cancelRequested || !isActive
                                } to null
                            }
                            else -> {
                                val resolver = activeSafResolver ?: throw IllegalStateException("Carpeta no disponible")
                                MultiFormatImporter.loadItemFromSaf(resolver, item, tmpDir, { cancelRequested || !isActive })
                            }
                        }
                    }
                    getApplication<Application>().contentResolver.openOutputStream(uri)?.use { os ->
                        MultiFormatImporter.batchConvertToZip(
                            outputStream = os,
                            items = selected,
                            loader = loader,
                            options = s.options,
                            tempDir = tmpDir,
                            isCancelled = { cancelRequested || !isActive }
                        ) { done, total, line ->
                            _state.update { st -> st.copy(progressDone = done, progressTotal = total, busyDetail = line) }
                            appendLog(line)
                        }
                    } ?: throw IllegalStateException("No se pudo abrir el ZIP de salida")
                }
                val msg = "Lote listo: $count archivo(s) exportado(s) desde ${selected.size} origen(es)."
                appendLog(msg)
                _state.update { it.copy(statusBanner = msg) }
            } catch (_: CancellationException) {
                _state.update { it.copy(statusBanner = "Exportación por lotes cancelada") }
            } catch (e: Exception) {
                appendLog("ERROR lote: ${e.message}")
                _state.update { it.copy(statusBanner = "Error lote: ${e.message}") }
            } finally {
                _state.update { it.copy(isBusy = false, busyDetail = "", progressDone = 0, progressTotal = 0) }
            }
        }
    }

    private suspend fun copyUriToFile(ctx: Application, uri: Uri, target: File, displayName: String) {
        val totalSize = queryFileSize(ctx, uri)
        var copied = 0L
        var lastReportMs = 0L
        val buf = ByteArray(256 * 1024)
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(target).use { fos ->
                while (!cancelRequested) {
                    val n = input.read(buf)
                    if (n < 0) break
                    fos.write(buf, 0, n)
                    copied += n
                    val now = System.currentTimeMillis()
                    if (totalSize > 15L * 1024L * 1024L && now - lastReportMs > 180L) {
                        lastReportMs = now
                        val doneMb = (copied / (1024L * 1024L)).toInt()
                        val totalMb = (totalSize / (1024L * 1024L)).toInt().coerceAtLeast(1)
                        val detail = "$displayName · ${ExportPlanner.formatBytes(copied)} / ${ExportPlanner.formatBytes(totalSize)}"
                        _state.update { st ->
                            st.copy(progressDone = doneMb, progressTotal = totalMb, busyDetail = detail)
                        }
                    }
                }
            }
        } ?: throw IllegalStateException("No se pudo leer el archivo seleccionado")
        if (cancelRequested) {
            target.delete()
            throw CancellationException("Copy cancelled")
        }
    }

    private fun loadSf2Immediate(uri: Uri, name: String) {
        cancelRequested = false
        activeJob = viewModelScope.launch {
            _state.update { it.copy(isBusy = true, progressDone = 0, progressTotal = 0, busyDetail = name) }
            try {
                val ctx = getApplication<Application>()
                val (sf, newCacheFile) = withContext(Dispatchers.IO) {
                    val totalSize = queryFileSize(ctx, uri)
                    // Unique file avoids overwriting the RandomAccessFile held by the currently open SF2
                    val cacheFile = File(ctx.cacheDir, "active_soundfont_${System.currentTimeMillis()}.sf2")
                    var copied = 0L
                    var lastReportMs = 0L
                    val buf = ByteArray(256 * 1024)
                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(cacheFile).use { fos ->
                            while (isActive && !cancelRequested) {
                                val n = input.read(buf)
                                if (n < 0) break
                                fos.write(buf, 0, n)
                                copied += n
                                val now = System.currentTimeMillis()
                                if (totalSize > 20L * 1024L * 1024L && now - lastReportMs > 180L) {
                                    lastReportMs = now
                                    val doneMb = (copied / (1024L * 1024L)).toInt()
                                    val totalMb = (totalSize / (1024L * 1024L)).toInt().coerceAtLeast(1)
                                    val detail = stringsFor(_state.value.language).loadingFileProgressFmt(
                                        ExportPlanner.formatBytes(copied),
                                        ExportPlanner.formatBytes(totalSize)
                                    )
                                    _state.update { st ->
                                        st.copy(progressDone = doneMb, progressTotal = totalMb, busyDetail = detail)
                                    }
                                }
                            }
                        }
                    } ?: throw IllegalStateException("No se pudo leer el archivo seleccionado")
                    if (cancelRequested) {
                        cacheFile.delete()
                        throw CancellationException("Load cancelled")
                    }
                    // Parse headers directly from disk — keeps multi-GB `smpl` block out of RAM
                    // If an SF3 was misnamed `.sf2`, transparently decode its Ogg Vorbis samples!
                    try {
                        val parsed = Sf2Parser.parseFile(cacheFile, name)
                        if (Sf3Decoder.isSf3(parsed)) {
                            parsed.close()
                            val decoded = Sf3Decoder.decodeSf3File(
                                sf3File = cacheFile,
                                displayName = name,
                                tempDir = ctx.cacheDir,
                                isCancelled = { cancelRequested || !isActive }
                            ) { d, t ->
                                val detail = stringsFor(_state.value.language).decodingSf3Fmt(d, t)
                                _state.update { st -> st.copy(progressDone = d, progressTotal = t, busyDetail = detail) }
                            }
                            cacheFile.delete()
                            decoded to null
                        } else {
                            parsed to cacheFile
                        }
                    } catch (e: Exception) {
                        cacheFile.delete()
                        throw e
                    }
                }
                applyLoadedSf2(sf, newCacheFile)
            } catch (_: CancellationException) {
                _state.update { it.copy(statusBanner = "Carga cancelada") }
            } catch (e: OutOfMemoryError) {
                appendLog("ERROR memoria: el SF2 excede la RAM disponible del dispositivo.")
                _state.update { it.copy(statusBanner = "Memoria insuficiente para este SF2") }
            } catch (e: Exception) {
                appendLog("ERROR SF2: ${e.message}")
                _state.update { it.copy(statusBanner = "Error: ${e.message}") }
            } finally {
                _state.update { it.copy(isBusy = false, busyDetail = "", progressDone = 0, progressTotal = 0) }
            }
        }
    }

    private suspend fun applyLoadedSf2(sf: Sf2Data, backingCacheFile: File? = null) {
        val oldSf = _state.value.sf2
        val oldCacheFile = activeSf2CacheFile
        val useGm = _state.value.options.useGmNames
        val (usable, cache, modules) = withContext(Dispatchers.Default) {
            val list = Sf2Parser.usablePresets(sf)
            val map = HashMap<Int, List<Sf2Zone>>(list.size)
            val modMap = HashMap<Int, String>(list.size)
            for (p in list) {
                map[p.index] = Sf2Parser.zonesForPreset(sf, p)
                modMap[p.index] = Sf2Parser.primaryModuleName(sf, p, useGm)
            }
            Triple(list, map, modMap)
        }
        zonesCache = cache
        moduleNamesCache = modules
        val allSelected = usable.map { it.index }.toSet()
        val firstPreset = usable.firstOrNull()
        val firstZones = firstPreset?.let { cache[it.index] }.orEmpty()
        val sizeLabel = ExportPlanner.formatBytes(sf.sizeBytes)
        val isHeavy = sf.sizeBytes >= 250L * 1024L * 1024L
        val banks = usable.map { it.bank }.distinct().sorted()

        val melodic = usable.count { !MidiTables.isDrumPreset(it.bank, it.name) }
        val drums = usable.size - melodic
        val emptyCount = usable.count { cache[it.index].isNullOrEmpty() }
        val bankBreakdown = usable.groupingBy { it.bank }.eachCount()
            .toSortedMap()
            .entries
            .take(12)
            .joinToString(", ") { (b, c) -> "B$b(${MidiTables.bankLabel(b)}): $c" }
        val stereo = sf.samples.count { it.type == 2 || it.type == 4 }
        val looped = sf.samples.count { it.loopEnd > it.loopStart }

        val firstWave = withContext(Dispatchers.IO) {
            firstZones.firstOrNull()?.let { synth.buildWaveform(it, sf) }
        }

        _state.update { s ->
            val updated = s.copy(
                sf2 = sf,
                sf2SizeLabel = sizeLabel,
                isHeavySf2 = isHeavy,
                presets = usable,
                availableBanks = banks,
                bankFilter = null,
                presetFilter = PresetFilter.ALL,
                customFolders = emptyMap(),
                selectedPresetIndices = allSelected,
                activePreset = firstPreset,
                activeZones = firstZones,
                activePresetName = firstPreset?.let { Sf2Parser.presetDisplayName(it, s.options.useGmNames) }.orEmpty(),
                activePresetIsDrum = firstPreset?.let { MidiTables.isDrumPreset(it.bank, it.name) } == true,
                waveform = firstWave,
                lastPlayedMidi = null,
                highlightedKeys = emptySet(),
                statusBanner = "Cargado: ${sf.fileName} (${usable.size} presets)"
            )
            recomputeDerived(updated)
        }
        activeSf2CacheFile = backingCacheFile
        if (oldSf != null && oldSf !== sf) {
            oldSf.close()
        }
        if (oldCacheFile != null && oldCacheFile != backingCacheFile) {
            oldCacheFile.delete()
        }
        val modeNote = if (sf.isDiskBacked) "streaming disco" else "RAM"
        appendLog("Cargado: ${sf.fileName} ($sizeLabel · $modeNote) — ${usable.size} presets")
        appendLog("Bancos: $bankBreakdown")
        appendLog("Estadísticas: $melodic melódicos, $drums batería/kits, $stereo estéreo enlazados, $looped/${sf.samples.size} con loop")
        if (emptyCount > 0) {
            appendLog("Nota: $emptyCount preset(s) no tienen zonas/samples válidos.")
        }
        if (isHeavy) {
            appendLog("AVISO: SF2 pesado ($sizeLabel). Modo optimizado activo; exporta por lotes para evitar lag.")
        }
    }

    private fun recomputeDerived(s: MainUiState): MainUiState {
        val sf = s.sf2 ?: return s.copy(presetSummaries = emptyList(), folderPreviews = emptyList())
        // Count drum presets per (bank, program) so displayed folder matches merged export folder
        val drumKitCounts = HashMap<Pair<Int, Int>, Int>()
        if (s.options.mergeDrums) {
            for (p in s.presets) {
                if (MidiTables.isDrumPreset(p.bank, p.name)) {
                    val key = p.bank to p.program
                    drumKitCounts[key] = (drumKitCounts[key] ?: 0) + 1
                }
            }
        }
        fun resolvedFolder(p: Sf2Preset, isDrum: Boolean): String {
            val hasCustom = !s.customFolders[p.index].isNullOrBlank()
            if (!hasCustom && isDrum && s.options.mergeDrums && (drumKitCounts[p.bank to p.program] ?: 0) > 1) {
                if (s.options.folderMode == FolderMode.PER_GM_CATEGORY) return "Drums"
                val progStr = p.program.toString().padStart(3, '0')
                val kitLabel = if (p.program == 0 && p.bank == 128) "Drum Kit"
                    else MidiTables.DRUM_KITS[p.program] ?: "Drum Kit $progStr"
                return sanitizeFolderName(kitLabel, "Drum Kit")
            }
            return ExportPlanner.folderForPreset(sf, p, s.options, s.customFolders)
        }

        val summaries = s.presets.map { p ->
            val display = Sf2Parser.presetDisplayName(p, s.options.useGmNames)
            val module = moduleNamesCache[p.index] ?: Sf2Parser.primaryModuleName(sf, p, s.options.useGmNames)
            val isDrum = MidiTables.isDrumPreset(p.bank, p.name)
            val folder = resolvedFolder(p, isDrum)
            val zCount = zonesCache[p.index]?.size ?: 0
            PresetSummary(
                preset = p,
                displayName = display,
                moduleName = module,
                folderName = folder,
                hasCustomFolder = !s.customFolders[p.index].isNullOrBlank(),
                isFavorite = s.favoriteKeys.contains(favKey(sf.fileName, p)),
                zoneCount = zCount,
                isDrum = isDrum,
                category = MidiTables.gmCategory(p.bank, p.program, p.name)
            )
        }
        val activeName = s.activePreset?.let { Sf2Parser.presetDisplayName(it, s.options.useGmNames) }.orEmpty()
        val activeFolder = s.activePreset?.let {
            resolvedFolder(it, MidiTables.isDrumPreset(it.bank, it.name))
        }.orEmpty()
        return recomputePreviews(
            s.copy(
                presetSummaries = summaries,
                activePresetName = activeName,
                activePresetFolder = activeFolder
            )
        )
    }

    private fun recomputePreviews(s: MainUiState): MainUiState {
        val sf = s.sf2 ?: return s.copy(
            folderPreviews = emptyList(),
            estimatedOutputBytes = 0L,
            estimatedOutputSizeLabel = "0 KB"
        )
        val previews = ExportPlanner.previewFolders(
            sf = sf,
            presets = s.presets,
            selectedIndices = s.selectedPresetIndices,
            options = s.options,
            zonesCache = zonesCache,
            customFolders = s.customFolders
        )
        val estBytes = previews.sumOf { it.estimatedBytes }
        return s.copy(
            folderPreviews = previews,
            estimatedOutputBytes = estBytes,
            estimatedOutputSizeLabel = ExportPlanner.formatBytes(estBytes)
        )
    }

    fun filteredSummaries(s: MainUiState): List<PresetSummary> {
        val q = s.searchQuery.trim().lowercase(Locale.getDefault())
        return s.presetSummaries.filter { item ->
            val passFilter = when (s.presetFilter) {
                PresetFilter.ALL -> true
                PresetFilter.MELODIC -> !item.isDrum
                PresetFilter.DRUMS -> item.isDrum
                PresetFilter.FAVORITES -> item.isFavorite
            }
            val passBank = s.bankFilter == null || item.preset.bank == s.bankFilter
            val passQuery = q.isEmpty() || matchesQuery(item, q)
            passFilter && passBank && passQuery
        }
    }

    fun selectPresetForAudition(preset: Sf2Preset, switchToTab: Boolean = true) {
        val sf = _state.value.sf2 ?: return
        val zones = zonesCache[preset.index] ?: Sf2Parser.zonesForPreset(sf, preset)
        val folder = _state.value.presetSummaries.firstOrNull { it.preset.index == preset.index }?.folderName
            ?: ExportPlanner.folderForPreset(sf, preset, _state.value.options, _state.value.customFolders)
        _state.update { s ->
            s.copy(
                activePreset = preset,
                activeZones = zones,
                activePresetName = Sf2Parser.presetDisplayName(preset, s.options.useGmNames),
                activePresetFolder = folder,
                activePresetIsDrum = MidiTables.isDrumPreset(preset.bank, preset.name),
                waveform = null,
                activeTab = if (switchToTab) StudioTab.AUDITION else s.activeTab
            )
        }
        // Build waveform off the main thread so disk-backed 3 GB SF2s never freeze the UI
        val firstZone = zones.firstOrNull() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val wave = synth.buildWaveform(firstZone, sf)
            _state.update { s ->
                if (s.activePreset?.index == preset.index && s.sf2 === sf) s.copy(waveform = wave) else s
            }
        }
    }

    fun stepAuditionPreset(delta: Int) {
        val list = _state.value.presets
        if (list.isEmpty()) return
        val currentIdx = list.indexOfFirst { it.index == _state.value.activePreset?.index }.takeIf { it >= 0 } ?: 0
        val nextIdx = (currentIdx + delta).mod(list.size)
        selectPresetForAudition(list[nextIdx], switchToTab = false)
    }

    fun suggestedExportFileName(): String {
        val sf = _state.value.sf2 ?: return "export.zip"
        val base = sanitizeFileName(
            sf.fileName.replace(Regex("""\.(sf2|sf3|sfz|nki|iso|bin|img|zip)$""", RegexOption.IGNORE_CASE), ""),
            "soundfont"
        )
        return when (_state.value.options.format) {
            ExportFormat.DWB -> "$base.dwb"
            ExportFormat.DWP -> "${base}_DWP.zip"
            ExportFormat.SF2 -> "${base}_SF2.zip"
            ExportFormat.SFZ -> "${base}_SFZ.zip"
            ExportFormat.WAV -> "${base}_WAV.zip"
        }
    }

    fun exportToZipUri(uri: Uri) {
        val s = _state.value
        val sf = s.sf2 ?: return
        cancelRequested = false
        activeJob = viewModelScope.launch {
            _state.update { it.copy(isBusy = true, busyDetail = "", progressDone = 0, progressTotal = s.selectedPresetIndices.size) }
            try {
                var lastUiMs = 0L
                val count = withContext(Dispatchers.IO) {
                    if (s.options.format == ExportFormat.DWB) {
                        val entries = s.presets
                            .filter { s.selectedPresetIndices.contains(it.index) }
                            .take(16)
                            .map { p ->
                                val name = Sf2Parser.presetDisplayName(p, s.options.useGmNames)
                                val zones = zonesCache[p.index] ?: Sf2Parser.zonesForPreset(sf, p)
                                name to zones
                            }
                        val dwbBytes = DwpWriter.makeDwb(entries, sf, s.options) { cancelRequested || !isActive }
                        getApplication<Application>().contentResolver.openOutputStream(uri)?.use {
                            it.write(dwbBytes)
                        } ?: throw IllegalStateException("No se pudo abrir el destino para escritura")
                        entries.size
                    } else {
                        getApplication<Application>().contentResolver.openOutputStream(uri)?.use { os ->
                            ExportPlanner.writeZip(
                                outputStream = os,
                                sf = sf,
                                presets = s.presets,
                                selectedIndices = s.selectedPresetIndices,
                                options = s.options,
                                zonesCache = zonesCache,
                                customFolders = s.customFolders,
                                tempDir = getApplication<Application>().cacheDir,
                                isCancelled = { cancelRequested || !isActive }
                            ) { done, total, line ->
                                val now = System.currentTimeMillis()
                                if (now - lastUiMs > 120L || done == total) {
                                    lastUiMs = now
                                    _state.update { st -> st.copy(progressDone = done, progressTotal = total, busyDetail = line) }
                                    appendLog("  $line")
                                }
                            }
                        } ?: throw IllegalStateException("No se pudo abrir el archivo ZIP para escritura")
                    }
                }
                val msg = if (s.options.format == ExportFormat.DWB) {
                    "Listo: banco .dwb con $count programas."
                } else {
                    "Listo: ZIP con $count archivos organizados en carpetas."
                }
                appendLog(msg)
                _state.update { it.copy(statusBanner = msg) }
                advanceQueueIfAny()
            } catch (_: CancellationException) {
                _state.update { it.copy(statusBanner = "Exportación cancelada") }
            } catch (e: OutOfMemoryError) {
                appendLog("ERROR memoria exportando: activa Modo optimizado o selecciona menos presets.")
                _state.update { it.copy(statusBanner = "Memoria insuficiente — prueba en lotes pequeños") }
            } catch (e: Exception) {
                appendLog("ERROR exportando: ${e.message}")
                _state.update { it.copy(statusBanner = "Error: ${e.message}") }
            } finally {
                _state.update { it.copy(isBusy = false, busyDetail = "", progressDone = 0, progressTotal = 0) }
            }
        }
    }

    fun exportToFolderTreeUri(treeUri: Uri) {
        val s = _state.value
        val sf = s.sf2 ?: return
        if (s.options.format == ExportFormat.DWB) {
            appendLog("El formato DWB es un solo archivo; usa Exportar .dwb.")
            return
        }
        cancelRequested = false
        activeJob = viewModelScope.launch {
            _state.update { it.copy(isBusy = true, busyDetail = "", progressDone = 0, progressTotal = s.selectedPresetIndices.size) }
            try {
                var lastUiMs = 0L
                val count = withContext(Dispatchers.IO) {
                    ExportPlanner.writeToDirectoryTree(
                        context = getApplication(),
                        treeUri = treeUri,
                        sf = sf,
                        presets = s.presets,
                        selectedIndices = s.selectedPresetIndices,
                        options = s.options,
                        zonesCache = zonesCache,
                        customFolders = s.customFolders,
                        isCancelled = { cancelRequested || !isActive }
                    ) { done, total, line ->
                        val now = System.currentTimeMillis()
                        if (now - lastUiMs > 120L || done == total) {
                            lastUiMs = now
                            _state.update { st -> st.copy(progressDone = done, progressTotal = total, busyDetail = line) }
                            appendLog("  $line")
                        }
                    }
                }
                val msg = "Listo: $count archivos guardados en carpetas por instrumento."
                appendLog(msg)
                _state.update { it.copy(statusBanner = msg) }
                advanceQueueIfAny()
            } catch (_: CancellationException) {
                _state.update { it.copy(statusBanner = "Exportación cancelada") }
            } catch (e: OutOfMemoryError) {
                appendLog("ERROR memoria exportando carpetas: selecciona menos presets.")
                _state.update { it.copy(statusBanner = "Memoria insuficiente — prueba en lotes pequeños") }
            } catch (e: Exception) {
                appendLog("ERROR carpetas: ${e.message}")
                _state.update { it.copy(statusBanner = "Error: ${e.message}") }
            } finally {
                _state.update { it.copy(isBusy = false, busyDetail = "", progressDone = 0, progressTotal = 0) }
            }
        }
    }

    private fun advanceQueueIfAny() {
        val q = _state.value.queue
        if (q.isEmpty()) return
        val next = q.first()
        _state.update { it.copy(queue = q.drop(1)) }
        appendLog("Cargando siguiente de la cola: ${next.fileName}")
        loadSf2Immediate(Uri.parse(next.uriString), next.fileName)
    }

    fun exportCsvToUri(uri: Uri) {
        val s = _state.value
        val sf = s.sf2 ?: return
        viewModelScope.launch {
            try {
                val csv = withContext(Dispatchers.Default) {
                    ExportPlanner.buildCsv(sf, s.presets, s.selectedPresetIndices, s.options, zonesCache, s.customFolders)
                }
                withContext(Dispatchers.IO) {
                    getApplication<Application>().contentResolver.openOutputStream(uri)?.use {
                        it.write(csv.toByteArray(Charsets.UTF_8))
                    }
                }
                appendLog("CSV exportado (${s.presets.size} presets).")
                _state.update { it.copy(statusBanner = "CSV exportado correctamente") }
            } catch (e: Exception) {
                appendLog("ERROR CSV: ${e.message}")
            }
        }
    }

    fun exportSettingsJsonToUri(uri: Uri) {
        val s = _state.value
        val o = s.options
        val json = JSONObject().apply {
            put("mergeDrums", o.mergeDrums)
            put("gmNames", o.useGmNames)
            put("skipEmpty", o.skipEmpty)
            put("readme", o.includeReadme)
            put("wrapInRootFolder", o.wrapInRootFolder)
            put("folderMode", o.folderMode.name)
            put("splitMode", o.splitMode.name)
            put("format", o.format.name)
            put("namePattern", o.namePattern.name)
            put("transpose", o.transpose)
            put("gainDb", o.gainDb.toDouble())
            put("normalize", o.normalize)
            put("trimSilence", o.trimSilence)
            put("toMono", o.toMono)
            put("reverse", o.reverse)
            put("fadeMs", o.fadeMs)
            put("fastMode", o.fastMode)
            put("lang", s.language.code)
        }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    getApplication<Application>().contentResolver.openOutputStream(uri)?.use {
                        it.write(json.toString(2).toByteArray(Charsets.UTF_8))
                    }
                }
                appendLog("Ajustes guardados en JSON.")
                _state.update { it.copy(statusBanner = "Ajustes guardados") }
            } catch (e: Exception) {
                appendLog("ERROR guardando ajustes: ${e.message}")
            }
        }
    }

    fun importSettingsJsonFromUri(uri: Uri) {
        viewModelScope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    String(readUriBytes(getApplication(), uri), Charsets.UTF_8)
                }
                val j = JSONObject(text)
                val nextOpts = _state.value.options.let { cur ->
                    cur.copy(
                        mergeDrums = j.optBoolean("mergeDrums", cur.mergeDrums),
                        useGmNames = j.optBoolean("gmNames", cur.useGmNames),
                        skipEmpty = j.optBoolean("skipEmpty", cur.skipEmpty),
                        includeReadme = j.optBoolean("readme", cur.includeReadme),
                        wrapInRootFolder = j.optBoolean("wrapInRootFolder", cur.wrapInRootFolder),
                        folderMode = FolderMode.entries.firstOrNull { it.name.equals(j.optString("folderMode"), true) } ?: cur.folderMode,
                        splitMode = SplitMode.entries.firstOrNull { it.name.equals(j.optString("splitMode"), true) } ?: cur.splitMode,
                        format = ExportFormat.entries.firstOrNull { it.name.equals(j.optString("format"), true) } ?: cur.format,
                        namePattern = NamePattern.entries.firstOrNull { it.name.equals(j.optString("namePattern"), true) } ?: cur.namePattern,
                        transpose = j.optInt("transpose", cur.transpose).coerceIn(-24, 24),
                        gainDb = j.optDouble("gainDb", cur.gainDb.toDouble()).toFloat().coerceIn(-24f, 24f),
                        normalize = j.optBoolean("normalize", cur.normalize),
                        trimSilence = j.optBoolean("trimSilence", cur.trimSilence),
                        toMono = j.optBoolean("toMono", cur.toMono),
                        reverse = j.optBoolean("reverse", cur.reverse),
                        fadeMs = j.optInt("fadeMs", cur.fadeMs).coerceIn(0, 500),
                        fastMode = j.optBoolean("fastMode", cur.fastMode)
                    )
                }
                val lang = AppLanguage.entries.firstOrNull { it.code == j.optString("lang") } ?: _state.value.language
                _state.update { s -> recomputeDerived(s.copy(options = nextOpts, language = lang)) }
                settingsStore.saveOptions(nextOpts)
                settingsStore.saveLanguage(lang)
                appendLog("Ajustes cargados desde JSON.")
                _state.update { it.copy(statusBanner = "Ajustes cargados") }
            } catch (e: Exception) {
                appendLog("ERROR cargando ajustes: ${e.message}")
            }
        }
    }

    // --- Audition & MIDI ---

    fun setOctave(oct: Int) { _state.update { it.copy(octave = oct.coerceIn(1, 7)) } }
    fun setVelocity(vel: Int) { _state.update { it.copy(velocity = vel.coerceIn(1, 127)) } }
    fun setVolume(vol: Float) {
        val clamped = vol.coerceIn(0f, 1f)
        synth.masterVolume = clamped
        _state.update { it.copy(volume = clamped) }
    }

    private fun flashKey(midi: Int, clearMs: Long = 350L) {
        _state.update { it.copy(lastPlayedMidi = midi, highlightedKeys = it.highlightedKeys + midi) }
        highlightClearJob?.cancel()
        highlightClearJob = viewModelScope.launch {
            delay(clearMs)
            _state.update { it.copy(highlightedKeys = emptySet()) }
        }
    }

    fun playNote(midi: Int) {
        val s = _state.value
        val sf = s.sf2 ?: return
        if (s.activeZones.isEmpty()) return
        flashKey(midi)
        viewModelScope.launch(Dispatchers.Default) {
            val hit = synth.triggerNote(sf, s.activeZones, midi, s.velocity)
            if (hit.isEmpty()) {
                appendLog("Sin zona para nota $midi (${MidiTables.noteName(midi)})")
            } else {
                val wave = synth.buildWaveform(hit.first(), sf)
                val drumSuffix = if (s.activePresetIsDrum) {
                    MidiTables.DRUM_NOTES[midi]?.let { " ($it)" }.orEmpty()
                } else ""
                _state.update { it.copy(waveform = wave) }
                appendLog("♪ ${MidiTables.noteName(midi)} [$midi]$drumSuffix · ${hit.size} zona(s)")
            }
        }
    }

    fun playScale() {
        val s = _state.value
        val sf = s.sf2 ?: return
        val base = (s.octave + 1) * 12
        val notes = listOf(0, 2, 4, 5, 7, 9, 11, 12).map { base + it }
        val presetIdx = s.activePreset?.index
        synth.playSequence(sf, s.activeZones, notes, stepMs = 240, velocity = s.velocity) { n, hit ->
            flashKey(n, clearMs = 260)
            hit.firstOrNull()?.let { z ->
                viewModelScope.launch(Dispatchers.IO) {
                    val w = synth.buildWaveform(z, sf)
                    _state.update { st ->
                        if (st.activePreset?.index == presetIdx && st.sf2 === sf) st.copy(waveform = w) else st
                    }
                }
            }
        }
    }

    fun playChord() {
        val s = _state.value
        val sf = s.sf2 ?: return
        val base = (s.octave + 1) * 12
        val notes = listOf(0, 4, 7, 12).map { base + it }
        _state.update { it.copy(highlightedKeys = notes.toSet(), lastPlayedMidi = base) }
        highlightClearJob?.cancel()
        highlightClearJob = viewModelScope.launch {
            delay(650)
            _state.update { it.copy(highlightedKeys = emptySet()) }
        }
        synth.playSequence(sf, s.activeZones, notes, stepMs = 25, velocity = s.velocity)
    }

    fun playArpeggio() {
        val s = _state.value
        val sf = s.sf2 ?: return
        val base = (s.octave + 1) * 12
        val notes = listOf(0, 4, 7, 12, 16, 19, 24, 19, 16, 12, 7, 4).map { base + it }
        synth.playSequence(sf, s.activeZones, notes, stepMs = 160, velocity = s.velocity) { n, _ ->
            flashKey(n, clearMs = 200)
        }
    }

    fun stopAllAudio() {
        synth.stopAll()
        _state.update { it.copy(midiPlaying = false, highlightedKeys = emptySet()) }
    }

    fun loadMidiFromUri(uri: Uri) {
        val ctx = getApplication<Application>()
        val name = queryFileName(ctx, uri) ?: "track.mid"
        viewModelScope.launch {
            try {
                val info = withContext(Dispatchers.IO) {
                    val bytes = readUriBytes(ctx, uri)
                    MidiParser.parse(bytes, name)
                }
                _state.update { it.copy(midiInfo = info) }
                appendLog("MIDI cargado: $name (${info.notes.size} notas, ${String.format(Locale.US, "%.1f", info.durationSec)} s)")
            } catch (e: Exception) {
                appendLog("ERROR MIDI: ${e.message}")
            }
        }
    }

    fun playMidi() {
        val s = _state.value
        val sf = s.sf2 ?: return
        val midi = s.midiInfo ?: return
        _state.update { it.copy(midiPlaying = true) }
        appendLog("Reproduciendo MIDI con ${s.activePresetName}…")
        synth.playMidi(
            sf = sf,
            zones = s.activeZones,
            midi = midi,
            onFinished = { _state.update { it.copy(midiPlaying = false, highlightedKeys = emptySet()) } },
            onNote = { n, _ -> flashKey(n, clearMs = 220) }
        )
    }

    fun stopMidi() {
        synth.stopMidi()
        _state.update { it.copy(midiPlaying = false, highlightedKeys = emptySet()) }
        appendLog("MIDI detenido.")
    }

    // --- DWP Inspector ---

    fun inspectDwpFromUri(uri: Uri) {
        val ctx = getApplication<Application>()
        val name = queryFileName(ctx, uri) ?: "instrument.dwp"
        viewModelScope.launch {
            _state.update { it.copy(isBusy = true) }
            try {
                val res = withContext(Dispatchers.IO) {
                    val bytes = readUriBytes(ctx, uri)
                    DwpWriter.inspectDwp(bytes, name)
                }
                _state.update { it.copy(dwpInspection = res) }
                appendLog("DWP leído: $name — ${res.instrumentName}, ${res.zones.size} zonas")
            } catch (e: Exception) {
                appendLog("ERROR DWP: ${e.message}")
                _state.update { it.copy(statusBanner = "Error DWP: ${e.message}") }
            } finally {
                _state.update { it.copy(isBusy = false) }
            }
        }
    }

    fun exportInspectorZip(uri: Uri, asSfz: Boolean) {
        val res = _state.value.dwpInspection ?: return
        viewModelScope.launch {
            _state.update { it.copy(isBusy = true) }
            try {
                val count = withContext(Dispatchers.IO) {
                    getApplication<Application>().contentResolver.openOutputStream(uri)?.use { os ->
                        ExportPlanner.writeInspectorZip(os, res, asSfz)
                    } ?: throw IllegalStateException("No se pudo escribir el ZIP")
                }
                val label = if (asSfz) "SFZ + WAV" else "WAV"
                appendLog("Inspector DWP exportado ($label): $count archivos en carpeta '${res.instrumentName}/'")
                _state.update { it.copy(statusBanner = "Exportado $label ($count archivos)") }
            } catch (e: Exception) {
                appendLog("ERROR inspector ZIP: ${e.message}")
            } finally {
                _state.update { it.copy(isBusy = false) }
            }
        }
    }

    fun matchesQuery(summary: PresetSummary, q: String): Boolean {
        return summary.displayName.lowercase(Locale.getDefault()).contains(q) ||
            summary.preset.name.lowercase(Locale.getDefault()).contains(q) ||
            summary.moduleName.lowercase(Locale.getDefault()).contains(q) ||
            summary.folderName.lowercase(Locale.getDefault()).contains(q) ||
            summary.category.lowercase(Locale.getDefault()).contains(q) ||
            summary.preset.bank.toString().contains(q) ||
            summary.preset.program.toString().contains(q)
    }

    private fun readUriBytes(ctx: Application, uri: Uri): ByteArray {
        return ctx.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
            }
            out.toByteArray()
        } ?: throw IllegalStateException("No se pudo leer el archivo seleccionado")
    }

    private fun queryFileName(ctx: Application, uri: Uri): String? {
        return ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment
    }

    private fun queryFileSize(ctx: Application, uri: Uri): Long {
        return ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
        } ?: -1L
    }
}
