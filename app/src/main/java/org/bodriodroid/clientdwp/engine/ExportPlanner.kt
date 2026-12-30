package org.bodriodroid.clientdwp.engine

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream
import java.util.concurrent.CancellationException
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Organizes exported instruments so EVERY instrument gets its own dedicated folder
 * inside the ZIP archive or target SAF directory (e.g. Strings/0-048 Strings.dwp).
 */
object ExportPlanner {

    sealed class ExportUnit {
        abstract val displayName: String
        abstract val folderName: String
        abstract val isDrum: Boolean
        abstract val zones: List<Sf2Zone>

        data class MelodicPreset(
            val preset: Sf2Preset,
            override val displayName: String,
            val moduleName: String,
            override val folderName: String,
            val fileBaseName: String,
            override val zones: List<Sf2Zone>
        ) : ExportUnit() {
            override val isDrum: Boolean = MidiTables.isDrumPreset(preset.bank, preset.name)
        }

        data class MergedDrums(
            override val displayName: String = "Drum Kit",
            override val folderName: String = "Drum Kit",
            val fileBaseName: String = "128-000 Drum Kit",
            override val zones: List<Sf2Zone>
        ) : ExportUnit() {
            override val isDrum: Boolean = true
        }
    }

    fun folderForPreset(
        sf: Sf2Data,
        preset: Sf2Preset,
        options: ConversionOptions,
        customFolders: Map<Int, String> = emptyMap()
    ): String {
        val override = customFolders[preset.index]?.trim()
        if (!override.isNullOrEmpty()) {
            return sanitizeFolderName(override, fallback = "Instrument")
        }
        val isDrum = MidiTables.isDrumPreset(preset.bank, preset.name)
        val raw = when {
            isDrum && options.mergeDrums && preset.program == 0 && preset.bank == 128 &&
                (preset.name.isBlank() || MidiTables.DRUM_KITS[preset.program] == null) -> "Drum Kit"
            options.folderMode == FolderMode.PER_SF2_MODULE ->
                Sf2Parser.primaryModuleName(sf, preset, options.useGmNames)
            options.folderMode == FolderMode.PER_GM_CATEGORY ->
                MidiTables.gmCategory(preset.bank, preset.program, preset.name)
            else -> {
                // PER_INSTRUMENT: clean preset name without bank/prog prefix so e.g. "Strings" -> "Strings/"
                val name = Sf2Parser.presetDisplayName(preset, options.useGmNames)
                cleanInstrumentFolderName(name)
            }
        }
        return sanitizeFolderName(raw, fallback = "Instrument")
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(java.util.Locale.US, "%.0f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(java.util.Locale.US, "%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format(java.util.Locale.US, "%.2f GB", gb)
    }

    fun estimateZonesBytes(zones: List<Sf2Zone>, options: ConversionOptions): Long {
        var total = 0L
        for (z in zones) {
            val frames = (z.left.end - z.left.start).coerceAtLeast(1).toLong()
            val channels = if (z.right != null && !options.toMono) 2L else 1L
            total += when (options.format) {
                ExportFormat.DWP, ExportFormat.DWB -> {
                    val paddedFrames = ((frames + 511L) / 512L) * 512L + 512L
                    paddedFrames * channels * 4L + 1024L
                }
                ExportFormat.SFZ, ExportFormat.WAV, ExportFormat.SF2 -> frames * channels * 2L + 128L
            }
        }
        return total
    }

    private fun cleanInstrumentFolderName(name: String): String {
        // If someone has "048 Strings" or "000-048 Strings", keep the instrument label clean
        val stripped = name.replace(Regex("""^\d{1,3}(?:[-_]\d{1,3})?\s+"""), "").trim()
        return stripped.ifBlank { name }
    }

    fun fileNameForPreset(preset: Sf2Preset, displayName: String, pattern: NamePattern): String {
        val prog = preset.program.toString().padStart(3, '0')
        return when (pattern) {
            NamePattern.NAME -> sanitizeFileName(displayName)
            NamePattern.PROG_NAME -> sanitizeFileName("$prog $displayName")
            NamePattern.BANK_NAME -> sanitizeFileName("${preset.bank} $displayName")
            NamePattern.BANK_PROG_NAME -> sanitizeFileName("${preset.bank}-$prog $displayName")
        }
    }

    fun buildUnits(
        sf: Sf2Data,
        presets: List<Sf2Preset>,
        selectedIndices: Set<Int>,
        options: ConversionOptions,
        zonesCache: Map<Int, List<Sf2Zone>> = emptyMap(),
        customFolders: Map<Int, String> = emptyMap()
    ): List<ExportUnit> {
        val units = ArrayList<ExportUnit>()
        // Group drum presets by (bank, program) so e.g. 128:000 and 128:001 (or XG 127:xxx)
        // ALWAYS stay counted and exported as distinct kits while same-kit split hits merge cleanly.
        val drumGroups = LinkedHashMap<Pair<Int, Int>, MutableList<Pair<Sf2Preset, List<Sf2Zone>>>>()

        for (p in presets) {
            if (!selectedIndices.contains(p.index)) continue
            val zones = zonesCache[p.index] ?: Sf2Parser.zonesForPreset(sf, p)
            if (options.skipEmpty && zones.isEmpty()) continue
            val isDrum = MidiTables.isDrumPreset(p.bank, p.name)
            if (options.mergeDrums && isDrum && options.splitMode != SplitMode.SF2_MODULE) {
                val key = p.bank to p.program
                drumGroups.getOrPut(key) { ArrayList() }.add(p to zones)
                continue
            }
            val display = Sf2Parser.presetDisplayName(p, options.useGmNames)
            val module = Sf2Parser.primaryModuleName(sf, p, options.useGmNames)
            if (options.splitMode == SplitMode.SF2_MODULE) {
                // Each SF2 instrument (submodule) inside the preset becomes a
                // separate exported instrument with only its own zones.
                val byModule = LinkedHashMap<String, MutableList<Sf2Zone>>()
                for (z in zones) {
                    val key = z.moduleName.ifBlank { display }
                    byModule.getOrPut(key) { ArrayList() }.add(z)
                }
                for ((moduleName, moduleZones) in byModule) {
                    val folder = when {
                        !customFolders[p.index].isNullOrBlank() ->
                            folderForPreset(sf, p, options, customFolders)
                        options.folderMode == FolderMode.PER_GM_CATEGORY ->
                            MidiTables.gmCategory(p.bank, p.program, p.name)
                        else -> sanitizeFolderName(moduleName, fallback = "Instrument")
                    }
                    units.add(
                        ExportUnit.MelodicPreset(
                            preset = p,
                            displayName = moduleName,
                            moduleName = moduleName,
                            folderName = folder,
                            fileBaseName = fileNameForPreset(p, moduleName, options.namePattern),
                            zones = moduleZones
                        )
                    )
                }
                continue
            }
            val folder = if (options.splitMode == SplitMode.GM_XG_MODULE &&
                customFolders[p.index].isNullOrBlank()
            ) {
                // Separate by GM/XG module: bank family folder + category folder.
                val bankFolder = sanitizeFolderName(MidiTables.bankLabel(p.bank), fallback = "GM")
                val category = sanitizeFolderName(
                    MidiTables.gmCategory(p.bank, p.program, p.name), fallback = "Other"
                )
                "$bankFolder/$category"
            } else {
                folderForPreset(sf, p, options, customFolders)
            }
            val fileBase = fileNameForPreset(p, display, options.namePattern)
            units.add(
                ExportUnit.MelodicPreset(
                    preset = p,
                    displayName = display,
                    moduleName = module,
                    folderName = folder,
                    fileBaseName = fileBase,
                    zones = zones
                )
            )
        }

        for ((key, entries) in drumGroups) {
            val (bank, prog) = key
            if (entries.size == 1) {
                val (p, zones) = entries[0]
                val display = Sf2Parser.presetDisplayName(p, options.useGmNames)
                val module = Sf2Parser.primaryModuleName(sf, p, options.useGmNames)
                val folder = if (options.splitMode == SplitMode.GM_XG_MODULE &&
                    customFolders[p.index].isNullOrBlank()
                ) {
                    "${sanitizeFolderName(MidiTables.bankLabel(p.bank), "Drums")}/Drums"
                } else {
                    folderForPreset(sf, p, options, customFolders)
                }
                val fileBase = fileNameForPreset(p, display, options.namePattern)
                units.add(
                    ExportUnit.MelodicPreset(
                        preset = p,
                        displayName = display,
                        moduleName = module,
                        folderName = folder,
                        fileBaseName = fileBase,
                        zones = zones
                    )
                )
            } else {
                val mergedZones = entries.flatMap { it.second }
                val progStr = prog.toString().padStart(3, '0')
                val kitLabel = if (prog == 0 && bank == 128) {
                    "Drum Kit"
                } else {
                    MidiTables.DRUM_KITS[prog] ?: "Drum Kit $progStr"
                }
                val customOverride = entries.firstNotNullOfOrNull { customFolders[it.first.index]?.trim()?.takeIf { s -> s.isNotEmpty() } }
                val drumFolder = when {
                    customOverride != null -> sanitizeFolderName(customOverride, "Drum Kit")
                    options.splitMode == SplitMode.GM_XG_MODULE ->
                        "${sanitizeFolderName(MidiTables.bankLabel(bank), "Drums")}/Drums"
                    options.folderMode == FolderMode.PER_GM_CATEGORY -> "Drums"
                    else -> sanitizeFolderName(kitLabel, "Drum Kit")
                }
                val fileBase = sanitizeFileName("$bank-$progStr $kitLabel")
                units.add(
                    ExportUnit.MergedDrums(
                        displayName = kitLabel,
                        folderName = drumFolder,
                        fileBaseName = fileBase,
                        zones = mergedZones
                    )
                )
            }
        }
        return units
    }

    fun rootPrefix(sfName: String, options: ConversionOptions): String {
        if (!options.wrapInRootFolder) return ""
        val base = sanitizeFolderName(sfName.replace(Regex("""\.sf2$""", RegexOption.IGNORE_CASE), ""), "SoundFont")
        return "$base/"
    }

    fun previewFolders(
        sf: Sf2Data,
        presets: List<Sf2Preset>,
        selectedIndices: Set<Int>,
        options: ConversionOptions,
        zonesCache: Map<Int, List<Sf2Zone>> = emptyMap(),
        customFolders: Map<Int, String> = emptyMap()
    ): List<FolderPreview> {
        if (options.format == ExportFormat.DWB) {
            val capped = presets.filter { selectedIndices.contains(it.index) }.take(16)
            val allZones = capped.flatMap { zonesCache[it.index] ?: Sf2Parser.zonesForPreset(sf, it) }
            val outName = "${sanitizeFileName(sf.fileName.replace(Regex("""\.sf2$""", RegexOption.IGNORE_CASE), ""))}.dwb"
            return listOf(
                FolderPreview(
                    folderPath = "(banco DirectWave · hasta 16 canales)",
                    files = listOf(outName) + capped.mapIndexed { idx, p ->
                        "CH ${idx + 1}: ${Sf2Parser.presetDisplayName(p, options.useGmNames)}"
                    },
                    zoneCount = allZones.size,
                    isDrum = false,
                    estimatedBytes = estimateZonesBytes(allZones, options)
                )
            )
        }

        val units = buildUnits(sf, presets, selectedIndices, options, zonesCache, customFolders)
        val prefix = rootPrefix(sf.fileName, options)
        val grouped = LinkedHashMap<String, MutableList<ExportUnit>>()
        for (u in units) {
            val key = "$prefix${u.folderName}"
            grouped.getOrPut(key) { ArrayList() }.add(u)
        }

        return grouped.map { (folderPath, list) ->
            val files = ArrayList<String>()
            var zoneTotal = 0
            var bytesTotal = 0L
            var anyDrum = false
            var anyCustom = false
            for (u in list) {
                zoneTotal += u.zones.size
                bytesTotal += estimateZonesBytes(u.zones, options)
                if (u.isDrum) anyDrum = true
                if (u is ExportUnit.MelodicPreset && !customFolders[u.preset.index].isNullOrBlank()) {
                    anyCustom = true
                }
                val baseName = when (u) {
                    is ExportUnit.MelodicPreset -> u.fileBaseName
                    is ExportUnit.MergedDrums -> u.fileBaseName
                }
                when (options.format) {
                    ExportFormat.DWP -> files.add("$baseName.dwp")
                    ExportFormat.SF2 -> files.add("$baseName.sf2")
                    ExportFormat.SFZ -> {
                        files.add("$baseName.sfz")
                        files.add("samples/ (${u.zones.size} .wav)")
                    }
                    ExportFormat.WAV -> {
                        val samplePreview = u.zones.take(6).mapIndexed { idx, z ->
                            "${sanitizeFileName(z.left.name.ifBlank { "zona_$idx" })}.wav"
                        }
                        files.addAll(samplePreview)
                        if (u.zones.size > 6) files.add("… +${u.zones.size - 6} .wav más")
                    }
                    ExportFormat.DWB -> Unit
                }
            }
            FolderPreview(
                folderPath = "$folderPath/",
                files = files,
                zoneCount = zoneTotal,
                isDrum = anyDrum,
                estimatedBytes = bytesTotal,
                isCustom = anyCustom
            )
        }
    }

    /** Streams conversion output straight into a ZIP OutputStream with explicit folder entries per instrument. */
    fun writeZip(
        outputStream: OutputStream,
        sf: Sf2Data,
        presets: List<Sf2Preset>,
        selectedIndices: Set<Int>,
        options: ConversionOptions,
        zonesCache: Map<Int, List<Sf2Zone>> = emptyMap(),
        customFolders: Map<Int, String> = emptyMap(),
        tempDir: File? = null,
        isCancelled: () -> Boolean = { false },
        onProgress: (done: Int, total: Int, logLine: String) -> Unit
    ): Int {
        val units = buildUnits(sf, presets, selectedIndices, options, zonesCache, customFolders)
        if (units.isEmpty()) {
            throw IllegalStateException("No se encontró ningún preset con zonas/samples")
        }
        val prefix = rootPrefix(sf.fileName, options)
        val createdDirs = HashSet<String>()
        var fileCount = 0
        val wavScratch = ByteArray(64 * 1024)
        val dwpScratchFile = if (options.format == ExportFormat.DWP && tempDir != null) {
            File(tempDir, "clientdwp_zone_scratch.dwp")
        } else null

        ZipOutputStream(BufferedOutputStream(outputStream, 64 * 1024)).use { zos ->
            // In Optimized Mode, skip zlib compression on raw PCM float32/WAV audio (huge speed boost & anti-lag)
            zos.setLevel(if (options.fastMode) Deflater.NO_COMPRESSION else Deflater.BEST_SPEED)

            fun ensureDir(dirPath: String) {
                val normalized = dirPath.trim('/').split('/').filter { it.isNotEmpty() }
                var acc = ""
                for (part in normalized) {
                    acc += "$part/"
                    if (createdDirs.add(acc)) {
                        zos.putNextEntry(ZipEntry(acc))
                        zos.closeEntry()
                    }
                }
            }

            fun writeFile(entryPath: String, bytes: ByteArray) {
                val slash = entryPath.lastIndexOf('/')
                if (slash > 0) ensureDir(entryPath.substring(0, slash))
                zos.putNextEntry(ZipEntry(entryPath))
                zos.write(bytes)
                zos.closeEntry()
                fileCount++
            }

            val total = units.size
            val usedNamesPerDir = HashMap<String, MutableMap<String, Int>>()
            fun uniqueName(dir: String, rawFile: String): String {
                val map = usedNamesPerDir.getOrPut(dir) { HashMap() }
                val count = map.getOrDefault(rawFile, 0)
                map[rawFile] = count + 1
                if (count == 0) return rawFile
                val dot = rawFile.lastIndexOf('.')
                return if (dot > 0) {
                    "${rawFile.substring(0, dot)}_${count + 1}${rawFile.substring(dot)}"
                } else {
                    "${rawFile}_${count + 1}"
                }
            }

            units.forEachIndexed { idx, u ->
                if (isCancelled()) throw CancellationException("Export cancelled")
                val dir = "$prefix${u.folderName}"
                val baseName = when (u) {
                    is ExportUnit.MelodicPreset -> u.fileBaseName
                    is ExportUnit.MergedDrums -> u.fileBaseName
                }
                when (options.format) {
                    ExportFormat.DWP -> {
                        val fn = uniqueName(dir, "$baseName.dwp")
                        ensureDir(dir)
                        zos.putNextEntry(ZipEntry("$dir/$fn"))
                        val useScratch = if (options.fastMode) dwpScratchFile else null
                        DwpWriter.writeDwpTo(zos, u.displayName, u.zones, sf, options, useScratch, isCancelled)
                        zos.closeEntry()
                        fileCount++
                        onProgress(idx + 1, total, "$dir/$fn (${u.zones.size} zonas)")
                    }
                    ExportFormat.SF2 -> {
                        val fn = uniqueName(dir, "$baseName.sf2")
                        ensureDir(dir)
                        val bank = if (u is ExportUnit.MelodicPreset) u.preset.bank else 128
                        val prog = if (u is ExportUnit.MelodicPreset) u.preset.program else 0
                        val sf2Bytes = Sf2Writer.buildSingleSf2(u.displayName, bank, prog, u.zones, sf, options)
                        writeFile("$dir/$fn", sf2Bytes)
                        onProgress(idx + 1, total, "$dir/$fn (${u.zones.size} zonas)")
                    }
                    ExportFormat.SFZ -> {
                        val samplesDir = "$dir/samples"
                        ensureDir(samplesDir)
                        val sampleFiles = ArrayList<String>(u.zones.size)
                        u.zones.forEachIndexed { zi, z ->
                            if (isCancelled()) throw CancellationException("Export cancelled")
                            val rawWav = "${sanitizeFileName(u.displayName)}_$zi.wav"
                            val wavName = uniqueName(samplesDir, rawWav)
                            sampleFiles.add(wavName)
                            val pcm = AudioProcessor.extractZonePcm(
                                z = z,
                                sf = sf,
                                trimSilence = options.trimSilence,
                                toMono = options.toMono,
                                reverse = options.reverse,
                                fadeMs = options.fadeMs,
                                normalize = options.normalize
                            )
                            zos.putNextEntry(ZipEntry("$samplesDir/$wavName"))
                            AudioProcessor.writeWavTo(zos, pcm.pcm, pcm.channels, pcm.rate, wavScratch)
                            zos.closeEntry()
                            fileCount++
                        }
                        val sfzName = uniqueName(dir, "$baseName.sfz")
                        val sfzData = DwpWriter.makeSfzText(u.displayName, u.zones, sf, options, sampleFiles)
                        writeFile("$dir/$sfzName", sfzData)
                        onProgress(idx + 1, total, "$dir/$sfzName (+${sampleFiles.size} WAV)")
                    }
                    ExportFormat.WAV -> {
                        ensureDir(dir)
                        u.zones.forEachIndexed { zi, z ->
                            if (isCancelled()) throw CancellationException("Export cancelled")
                            val rawWav = "${sanitizeFileName(z.left.name.ifBlank { "zona_$zi" })}.wav"
                            val wavName = uniqueName(dir, rawWav)
                            val pcm = AudioProcessor.extractZonePcm(
                                z = z,
                                sf = sf,
                                trimSilence = options.trimSilence,
                                toMono = options.toMono,
                                reverse = options.reverse,
                                fadeMs = options.fadeMs,
                                normalize = options.normalize
                            )
                            zos.putNextEntry(ZipEntry("$dir/$wavName"))
                            AudioProcessor.writeWavTo(zos, pcm.pcm, pcm.channels, pcm.rate, wavScratch)
                            zos.closeEntry()
                            fileCount++
                        }
                        onProgress(idx + 1, total, "$dir/ (${u.zones.size} WAV)")
                    }
                    ExportFormat.DWB -> Unit
                }
            }

            if (options.includeReadme) {
                val readmeText = buildString {
                    appendLine("Convertido desde ${sf.fileName} con ClientDWP v1.0 (estilo ConvertWithMoss).")
                    appendLine("Estructura: cada instrumento está guardado en su propia carpeta.")
                    appendLine("Formato: ${options.format.name} · Instrumentos/kits: ${units.size} · Carpetas: ${createdDirs.size}")
                    appendLine("Modo optimizado: ${if (options.fastMode) "sí" else "no"}")
                    appendLine()
                    if (options.format == ExportFormat.DWP) {
                        appendLine("Cada .dwp es monolítico: samples embebidos en PCM float32 (tag 0x0205).")
                        appendLine("En FL Studio / DirectWave: descomprime las carpetas en tu librería y carga cualquier .dwp.")
                    } else if (options.format == ExportFormat.SFZ) {
                        appendLine("Cada carpeta contiene el .sfz y su subcarpeta samples/ con los WAV correspondientes.")
                    }
                }
                writeFile("${prefix}README.txt", readmeText.toByteArray(Charsets.UTF_8))
            }
        }
        return fileCount
    }

    /** Writes instrument folders directly to a user-chosen Android SAF directory tree. */
    fun writeToDirectoryTree(
        context: Context,
        treeUri: Uri,
        sf: Sf2Data,
        presets: List<Sf2Preset>,
        selectedIndices: Set<Int>,
        options: ConversionOptions,
        zonesCache: Map<Int, List<Sf2Zone>> = emptyMap(),
        customFolders: Map<Int, String> = emptyMap(),
        isCancelled: () -> Boolean = { false },
        onProgress: (done: Int, total: Int, logLine: String) -> Unit
    ): Int {
        val resolver = context.contentResolver
        val units = buildUnits(sf, presets, selectedIndices, options, zonesCache, customFolders)
        if (units.isEmpty()) {
            throw IllegalStateException("No se encontró ningún preset con zonas/samples")
        }
        val wavScratch = ByteArray(64 * 1024)
        val dwpScratchFile = if (options.format == ExportFormat.DWP) {
            File(context.cacheDir, "clientdwp_tree_scratch.dwp")
        } else null
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
        val dirCache = HashMap<String, Uri>()
        dirCache[""] = rootDocUri

        fun findChild(parentUri: Uri, displayName: String): Uri? {
            val parentId = DocumentsContract.getDocumentId(parentUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
            resolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE
                ),
                null,
                null,
                null
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (cursor.moveToNext()) {
                    if (nameIdx >= 0 && cursor.getString(nameIdx) == displayName &&
                        mimeIdx >= 0 && cursor.getString(mimeIdx) == DocumentsContract.Document.MIME_TYPE_DIR
                    ) {
                        return DocumentsContract.buildDocumentUriUsingTree(treeUri, cursor.getString(idIdx))
                    }
                }
            }
            return null
        }

        fun getOrCreateDir(relativePath: String): Uri {
            val parts = relativePath.trim('/').split('/').filter { it.isNotEmpty() }
            var currentKey = ""
            var currentUri = rootDocUri
            for (part in parts) {
                val nextKey = if (currentKey.isEmpty()) part else "$currentKey/$part"
                val cached = dirCache[nextKey]
                if (cached != null) {
                    currentUri = cached
                    currentKey = nextKey
                    continue
                }
                val existing = findChild(currentUri, part)
                val created = existing ?: DocumentsContract.createDocument(
                    resolver,
                    currentUri,
                    DocumentsContract.Document.MIME_TYPE_DIR,
                    part
                ) ?: throw IllegalStateException("No se pudo crear la carpeta $part")
                dirCache[nextKey] = created
                currentUri = created
                currentKey = nextKey
            }
            return currentUri
        }

        fun writeDoc(dirUri: Uri, fileName: String, mime: String, bytes: ByteArray) {
            val docUri = DocumentsContract.createDocument(resolver, dirUri, mime, fileName)
                ?: throw IllegalStateException("No se pudo crear el archivo $fileName")
            resolver.openOutputStream(docUri)?.use { it.write(bytes) }
                ?: throw IllegalStateException("No se pudo abrir $fileName para escritura")
        }

        val prefix = rootPrefix(sf.fileName, options).trimEnd('/')
        var fileCount = 0
        val total = units.size

        units.forEachIndexed { idx, u ->
            if (isCancelled()) throw CancellationException("Export cancelled")
            val relDir = if (prefix.isEmpty()) u.folderName else "$prefix/${u.folderName}"
            val dirUri = getOrCreateDir(relDir)
            val baseName = when (u) {
                is ExportUnit.MelodicPreset -> u.fileBaseName
                is ExportUnit.MergedDrums -> u.fileBaseName
            }
            when (options.format) {
                ExportFormat.DWP -> {
                    val docUri = DocumentsContract.createDocument(resolver, dirUri, "application/octet-stream", "$baseName.dwp")
                        ?: throw IllegalStateException("No se pudo crear $baseName.dwp")
                    resolver.openOutputStream(docUri)?.use { os ->
                        BufferedOutputStream(os, 64 * 1024).use { bos ->
                            val useScratch = if (options.fastMode) dwpScratchFile else null
                            DwpWriter.writeDwpTo(bos, u.displayName, u.zones, sf, options, useScratch, isCancelled)
                        }
                    } ?: throw IllegalStateException("No se pudo abrir $baseName.dwp para escritura")
                    fileCount++
                    onProgress(idx + 1, total, "$relDir/$baseName.dwp")
                }
                ExportFormat.SF2 -> {
                    val bank = if (u is ExportUnit.MelodicPreset) u.preset.bank else 128
                    val prog = if (u is ExportUnit.MelodicPreset) u.preset.program else 0
                    val sf2Bytes = Sf2Writer.buildSingleSf2(u.displayName, bank, prog, u.zones, sf, options)
                    writeDoc(dirUri, "$baseName.sf2", "application/octet-stream", sf2Bytes)
                    fileCount++
                    onProgress(idx + 1, total, "$relDir/$baseName.sf2")
                }
                ExportFormat.SFZ -> {
                    val samplesUri = getOrCreateDir("$relDir/samples")
                    val sampleNames = ArrayList<String>(u.zones.size)
                    u.zones.forEachIndexed { zi, z ->
                        if (isCancelled()) throw CancellationException("Export cancelled")
                        val wavName = "${sanitizeFileName(u.displayName)}_$zi.wav"
                        sampleNames.add(wavName)
                        val pcm = AudioProcessor.extractZonePcm(
                            z, sf, options.trimSilence, options.toMono, options.reverse, options.fadeMs, options.normalize
                        )
                        val docUri = DocumentsContract.createDocument(resolver, samplesUri, "audio/wav", wavName)
                            ?: throw IllegalStateException("No se pudo crear $wavName")
                        resolver.openOutputStream(docUri)?.use { os ->
                            BufferedOutputStream(os, 64 * 1024).use { bos ->
                                AudioProcessor.writeWavTo(bos, pcm.pcm, pcm.channels, pcm.rate, wavScratch)
                            }
                        } ?: throw IllegalStateException("No se pudo abrir $wavName para escritura")
                        fileCount++
                    }
                    val sfzData = DwpWriter.makeSfzText(u.displayName, u.zones, sf, options, sampleNames)
                    writeDoc(dirUri, "$baseName.sfz", "text/plain", sfzData)
                    fileCount++
                    onProgress(idx + 1, total, "$relDir/$baseName.sfz (+${sampleNames.size} WAV)")
                }
                ExportFormat.WAV -> {
                    u.zones.forEachIndexed { zi, z ->
                        if (isCancelled()) throw CancellationException("Export cancelled")
                        val wavName = "${sanitizeFileName(z.left.name.ifBlank { "zona_$zi" })}_$zi.wav"
                        val pcm = AudioProcessor.extractZonePcm(
                            z, sf, options.trimSilence, options.toMono, options.reverse, options.fadeMs, options.normalize
                        )
                        val docUri = DocumentsContract.createDocument(resolver, dirUri, "audio/wav", wavName)
                            ?: throw IllegalStateException("No se pudo crear $wavName")
                        resolver.openOutputStream(docUri)?.use { os ->
                            BufferedOutputStream(os, 64 * 1024).use { bos ->
                                AudioProcessor.writeWavTo(bos, pcm.pcm, pcm.channels, pcm.rate, wavScratch)
                            }
                        } ?: throw IllegalStateException("No se pudo abrir $wavName para escritura")
                        fileCount++
                    }
                    onProgress(idx + 1, total, "$relDir/ (${u.zones.size} WAV)")
                }
                ExportFormat.DWB -> Unit
            }
        }
        return fileCount
    }

    /** Writes a DWP inspector WAV or SFZ export into its own instrument folder inside a ZIP. */
    fun writeInspectorZip(
        outputStream: OutputStream,
        inspection: DwpInspectionResult,
        asSfz: Boolean
    ): Int {
        val folder = sanitizeFolderName(inspection.instrumentName, "DWP_Instrument")
        val usable = inspection.zones.filter { it.pcm != null }
        var count = 0
        ZipOutputStream(BufferedOutputStream(outputStream, 64 * 1024)).use { zos ->
            zos.setLevel(Deflater.BEST_SPEED)
            zos.putNextEntry(ZipEntry("$folder/"))
            zos.closeEntry()

            val sfzSb = StringBuilder()
            if (asSfz) {
                zos.putNextEntry(ZipEntry("$folder/samples/"))
                zos.closeEntry()
                sfzSb.append("// ${inspection.instrumentName} — convertido desde DWP\n<control>\ndefault_path=samples/\n\n<group>\n")
            }

            val wavScratch = ByteArray(64 * 1024)
            usable.forEachIndexed { i, z ->
                val pcm = z.pcm ?: return@forEachIndexed
                val fn = "${sanitizeFileName(z.name.ifBlank { "zona_$i" })}_$i.wav"
                val path = if (asSfz) "$folder/samples/$fn" else "$folder/$fn"
                zos.putNextEntry(ZipEntry(path))
                AudioProcessor.writeWavTo(zos, pcm, z.channels, z.rate.toInt().coerceAtLeast(8000), wavScratch)
                zos.closeEntry()
                count++

                if (asSfz) {
                    sfzSb.append("\n<region>\nsample=$fn\n")
                    sfzSb.append("lokey=${z.keyLow} hikey=${z.keyHigh} pitch_keycenter=${z.root}\n")
                    sfzSb.append("lovel=${z.velLow.coerceAtLeast(0)} hivel=${z.velHigh}\n")
                    if (z.loopMode != 0 && z.loopEnd > z.loopStart) {
                        sfzSb.append("loop_mode=${if (z.loopMode == 3) "loop_sustain" else "loop_continuous"}\n")
                        sfzSb.append("loop_start=${z.loopStart}\nloop_end=${z.loopEnd}\n")
                    }
                }
            }

            if (asSfz) {
                zos.putNextEntry(ZipEntry("$folder/${sanitizeFileName(inspection.instrumentName)}.sfz"))
                zos.write(sfzSb.toString().toByteArray(Charsets.UTF_8))
                zos.closeEntry()
                count++
            }
        }
        return count
    }

    /** Generates CSV list of presets matching the original HTML converter. */
    fun buildCsv(
        sf: Sf2Data,
        presets: List<Sf2Preset>,
        selectedIndices: Set<Int>,
        options: ConversionOptions,
        zonesCache: Map<Int, List<Sf2Zone>>,
        customFolders: Map<Int, String> = emptyMap()
    ): String {
        val sb = StringBuilder("banco,programa,estandar,nombre,modulo,carpeta,tipo,zonas,seleccionado\n")
        for (p in presets) {
            val name = Sf2Parser.presetDisplayName(p, options.useGmNames).replace("\"", "\"\"")
            val module = Sf2Parser.primaryModuleName(sf, p, options.useGmNames).replace("\"", "\"\"")
            val folder = folderForPreset(sf, p, options, customFolders).replace("\"", "\"\"")
            val zones = (zonesCache[p.index] ?: Sf2Parser.zonesForPreset(sf, p)).size
            val type = if (MidiTables.isDrumPreset(p.bank, p.name)) "bateria" else "melodico"
            val std = MidiTables.bankLabel(p.bank)
            val sel = if (selectedIndices.contains(p.index)) "si" else "no"
            sb.append("${p.bank},${p.program},$std,\"$name\",\"$module\",\"$folder\",$type,$zones,$sel\n")
        }
        return sb.toString()
    }
}
