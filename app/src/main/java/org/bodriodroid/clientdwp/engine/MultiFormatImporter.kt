package org.bodriodroid.clientdwp.engine

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.concurrent.CancellationException
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Unified multi-format container scanner and batch exporter (ConvertWithMoss-style):
 * supports `.zip` packs (multiple SF2/SF3/SFZ/NKI), SAF folders (SFZ/NKI/SF2/SF3/ISO),
 * and Akai S1000/S3000 `.iso` disc images.
 */
object MultiFormatImporter {

    fun detectFormat(fileName: String): SourceFormat? {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "sf2" -> SourceFormat.SF2
            "sf3" -> SourceFormat.SF3
            "sfz" -> SourceFormat.SFZ
            "nki" -> SourceFormat.NKI
            "iso", "bin", "img" -> SourceFormat.AKAI_ISO
            "zip" -> SourceFormat.ZIP
            else -> null
        }
    }

    /** Lists every convertible soundfont/instrument inside a `.zip` bundle without inflating audio into RAM. */
    fun scanZip(zipFile: File): List<SelectableSourceItem> {
        val items = ArrayList<SelectableSourceItem>()
        ZipFile(zipFile).use { zf ->
            val en = zf.entries()
            while (en.hasMoreElements()) {
                val e = en.nextElement()
                if (e.isDirectory) continue
                val norm = SampleFileResolver.normalize(e.name)
                if (norm.startsWith("__MACOSX/") || norm.substringAfterLast('/').startsWith("._")) continue
                val fmt = detectFormat(norm) ?: continue
                if (fmt == SourceFormat.ZIP) continue // skip nested zips
                items.add(
                    SelectableSourceItem(
                        id = "zip:$norm",
                        displayName = norm.substringAfterLast('/'),
                        relativePath = norm,
                        format = fmt,
                        sizeBytes = e.size.coerceAtLeast(0L),
                        selected = true
                    )
                )
            }
        }
        return items.sortedWith(compareBy({ it.format.ordinal }, { it.relativePath.lowercase() }))
    }

    /** Lists every convertible file inside a granted SAF folder tree. */
    fun scanSafFolder(resolver: SafTreeResolver): List<SelectableSourceItem> {
        val items = ArrayList<SelectableSourceItem>()
        for (rel in resolver.listFiles()) {
            val fileName = rel.substringAfterLast('/')
            if (fileName.startsWith("._")) continue
            val fmt = detectFormat(fileName) ?: continue
            if (fmt == SourceFormat.ZIP) continue
            items.add(
                SelectableSourceItem(
                    id = "saf:$rel",
                    displayName = fileName,
                    relativePath = rel,
                    format = fmt,
                    sizeBytes = resolver.sizeOf(rel),
                    selected = true
                )
            )
        }
        return items.sortedWith(compareBy({ it.format.ordinal }, { it.relativePath.lowercase() }))
    }

    /** Builds selectable items from an Akai S1000/S3000 ISO disc index. */
    fun itemsFromAkaiIndex(index: AkaiIsoParser.DiscIndex): List<SelectableSourceItem> {
        return index.programs.mapIndexed { i, p ->
            SelectableSourceItem(
                id = "iso:$i",
                displayName = p.name,
                relativePath = "${p.volumeName}/${p.name}",
                format = SourceFormat.AKAI_ISO,
                sizeBytes = p.lengthBytes.toLong(),
                selected = true,
                isProgramInsideIso = true,
                isoProgramIndex = i
            )
        }
    }

    /**
     * Loads a single [SelectableSourceItem] from a `.zip` archive into [Sf2Data].
     * Caller owns closing the returned [Sf2Data].
     */
    fun loadItemFromZip(
        zipFile: File,
        item: SelectableSourceItem,
        tempDir: File,
        isCancelled: () -> Boolean = { false },
        onDecodeProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): Pair<Sf2Data, File?> {
        ZipFile(zipFile).use { zf ->
            val resolver = ZipFileResolver(zf)
            return when (item.format) {
                SourceFormat.SF2, SourceFormat.SF3 -> {
                    val tmpFile = File(tempDir, "bundle_item_${System.currentTimeMillis()}.${item.format.name.lowercase()}")
                    resolver.openStream(item.relativePath)?.use { input ->
                        FileOutputStream(tmpFile).use { fos ->
                            val buf = ByteArray(128 * 1024)
                            while (true) {
                                if (isCancelled()) {
                                    tmpFile.delete()
                                    throw CancellationException("Cancelled")
                                }
                                val n = input.read(buf)
                                if (n < 0) break
                                fos.write(buf, 0, n)
                            }
                        }
                    } ?: throw IllegalStateException("No se encontró ${item.relativePath} en el ZIP")
                    val sf = if (item.format == SourceFormat.SF3 || Sf3Decoder.hasVorbisMagic(tmpFile)) {
                        Sf3Decoder.decodeSf3File(tmpFile, item.displayName, tempDir, isCancelled, onDecodeProgress).also {
                            tmpFile.delete()
                        }
                    } else {
                        Sf2Parser.parseFile(tmpFile, item.displayName)
                    }
                    sf to (if (item.format == SourceFormat.SF2 && tmpFile.exists()) tmpFile else null)
                }
                SourceFormat.SFZ -> {
                    val sf = SfzParser.loadSfzAsSf2(
                        sfzRelativePath = item.relativePath,
                        resolver = resolver,
                        displayName = item.displayName.substringBeforeLast('.'),
                        isCancelled = isCancelled
                    )
                    sf to null
                }
                SourceFormat.NKI -> {
                    val nkiBytes = resolver.openStream(item.relativePath)?.use { it.readBytes() }
                        ?: throw IllegalStateException("No se encontró ${item.relativePath} en el ZIP")
                    val sf = NkiParser.loadNkiAsSf2(nkiBytes, item.displayName, resolver, isCancelled)
                    sf to null
                }
                else -> throw IllegalStateException("Formato ${item.format.badge} no soportado dentro de ZIP.")
            }
        }
    }

    /** Loads a single [SelectableSourceItem] from a granted SAF folder into [Sf2Data]. */
    fun loadItemFromSaf(
        resolver: SafTreeResolver,
        item: SelectableSourceItem,
        tempDir: File,
        isCancelled: () -> Boolean = { false },
        onDecodeProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): Pair<Sf2Data, File?> {
        return when (item.format) {
            SourceFormat.SF2, SourceFormat.SF3, SourceFormat.AKAI_ISO -> {
                val ext = item.displayName.substringAfterLast('.', item.format.name.lowercase())
                val tmpFile = File(tempDir, "saf_item_${System.currentTimeMillis()}.$ext")
                resolver.openStream(item.relativePath)?.use { input ->
                    FileOutputStream(tmpFile).use { fos ->
                        val buf = ByteArray(128 * 1024)
                        while (true) {
                            if (isCancelled()) {
                                tmpFile.delete()
                                throw CancellationException("Cancelled")
                            }
                            val n = input.read(buf)
                            if (n < 0) break
                            fos.write(buf, 0, n)
                        }
                    }
                } ?: throw IllegalStateException("No se pudo leer ${item.relativePath}")
                if (item.format == SourceFormat.AKAI_ISO) {
                    val idx = AkaiIsoParser.indexDisc(tmpFile)
                    val sf = AkaiIsoParser.loadProgramsAsSf2(tmpFile, idx, null, item.displayName, isCancelled)
                    tmpFile.delete()
                    sf to null
                } else if (item.format == SourceFormat.SF3 || Sf3Decoder.hasVorbisMagic(tmpFile)) {
                    val sf = Sf3Decoder.decodeSf3File(tmpFile, item.displayName, tempDir, isCancelled, onDecodeProgress)
                    tmpFile.delete()
                    sf to null
                } else {
                    Sf2Parser.parseFile(tmpFile, item.displayName) to tmpFile
                }
            }
            SourceFormat.SFZ -> {
                val sf = SfzParser.loadSfzAsSf2(
                    sfzRelativePath = item.relativePath,
                    resolver = resolver,
                    displayName = item.displayName.substringBeforeLast('.'),
                    isCancelled = isCancelled
                )
                sf to null
            }
            SourceFormat.NKI -> {
                val bytes = resolver.openStream(item.relativePath)?.use { it.readBytes() }
                    ?: throw IllegalStateException("No se pudo leer ${item.relativePath}")
                NkiParser.loadNkiAsSf2(bytes, item.displayName, resolver, isCancelled) to null
            }
            SourceFormat.ZIP -> throw IllegalStateException("Abre el .zip directamente con el botón Elegir archivo.")
        }
    }

    /**
     * Batch-converts all selected items (from a `.zip` bundle or SAF folder) into ONE output ZIP
     * with a dedicated folder per source pack AND per instrument inside each pack.
     */
    fun batchConvertToZip(
        outputStream: OutputStream,
        items: List<SelectableSourceItem>,
        loader: (SelectableSourceItem) -> Pair<Sf2Data, File?>,
        options: ConversionOptions,
        tempDir: File,
        isCancelled: () -> Boolean = { false },
        onProgress: (done: Int, total: Int, logLine: String) -> Unit
    ): Int {
        if (items.isEmpty()) throw IllegalStateException("Selecciona al menos un archivo para convertir.")
        var exportedFiles = 0
        val createdDirs = HashSet<String>()
        val wavScratch = ByteArray(64 * 1024)
        val dwpScratch = File(tempDir, "batch_dwp_scratch.dwp")

        ZipOutputStream(BufferedOutputStream(outputStream, 64 * 1024)).use { zos ->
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

            fun writeEntry(path: String, bytes: ByteArray) {
                val slash = path.lastIndexOf('/')
                if (slash > 0) ensureDir(path.substring(0, slash))
                zos.putNextEntry(ZipEntry(path))
                zos.write(bytes)
                zos.closeEntry()
                exportedFiles++
            }

            val total = items.size
            val usedPerDir = HashMap<String, MutableMap<String, Int>>()
            fun uniqueName(dir: String, raw: String): String {
                val m = usedPerDir.getOrPut(dir) { HashMap() }
                val c = m.getOrDefault(raw, 0)
                m[raw] = c + 1
                if (c == 0) return raw
                val dot = raw.lastIndexOf('.')
                return if (dot > 0) "${raw.substring(0, dot)}_${c + 1}${raw.substring(dot)}" else "${raw}_${c + 1}"
            }

            items.forEachIndexed { i, item ->
                if (isCancelled()) throw CancellationException("Batch cancelled")
                var loadedSf: Sf2Data? = null
                var tmpBacking: File? = null
                try {
                    val pair = loader(item)
                    loadedSf = pair.first
                    tmpBacking = pair.second
                    val sf = loadedSf
                    val presets = Sf2Parser.usablePresets(sf)
                    val selected = presets.map { it.index }.toSet()
                    val units = ExportPlanner.buildUnits(sf, presets, selected, options)
                    val rootPack = if (items.size > 1) {
                        "${sanitizeFolderName(item.displayName.substringBeforeLast('.'), "Pack")}/"
                    } else ""

                    for (u in units) {
                        if (isCancelled()) throw CancellationException("Batch cancelled")
                        val dir = "$rootPack${u.folderName}"
                        val baseName = when (u) {
                            is ExportPlanner.ExportUnit.MelodicPreset -> u.fileBaseName
                            is ExportPlanner.ExportUnit.MergedDrums -> u.fileBaseName
                        }
                        when (options.format) {
                            ExportFormat.DWP -> {
                                val fn = uniqueName(dir, "$baseName.dwp")
                                ensureDir(dir)
                                zos.putNextEntry(ZipEntry("$dir/$fn"))
                                DwpWriter.writeDwpTo(
                                    zos, u.displayName, u.zones, sf, options,
                                    if (options.fastMode) dwpScratch else null,
                                    isCancelled
                                )
                                zos.closeEntry()
                                exportedFiles++
                            }
                            ExportFormat.SF2 -> {
                                val fn = uniqueName(dir, "$baseName.sf2")
                                val bank = if (u is ExportPlanner.ExportUnit.MelodicPreset) u.preset.bank else 128
                                val prog = if (u is ExportPlanner.ExportUnit.MelodicPreset) u.preset.program else 0
                                val sf2Bytes = Sf2Writer.buildSingleSf2(u.displayName, bank, prog, u.zones, sf, options)
                                writeEntry("$dir/$fn", sf2Bytes)
                            }
                            ExportFormat.SFZ -> {
                                val sDir = "$dir/samples"
                                ensureDir(sDir)
                                val sampleNames = ArrayList<String>(u.zones.size)
                                u.zones.forEachIndexed { zi, z ->
                                    if (isCancelled()) throw CancellationException("Batch cancelled")
                                    val wn = uniqueName(sDir, "${sanitizeFileName(u.displayName)}_$zi.wav")
                                    sampleNames.add(wn)
                                    val pcm = AudioProcessor.extractZonePcm(
                                        z, sf, options.trimSilence, options.toMono, options.reverse, options.fadeMs, options.normalize
                                    )
                                    zos.putNextEntry(ZipEntry("$sDir/$wn"))
                                    AudioProcessor.writeWavTo(zos, pcm.pcm, pcm.channels, pcm.rate, wavScratch)
                                    zos.closeEntry()
                                    exportedFiles++
                                }
                                val sfzName = uniqueName(dir, "$baseName.sfz")
                                val sfzBytes = DwpWriter.makeSfzText(u.displayName, u.zones, sf, options, sampleNames)
                                writeEntry("$dir/$sfzName", sfzBytes)
                            }
                            ExportFormat.WAV -> {
                                ensureDir(dir)
                                u.zones.forEachIndexed { zi, z ->
                                    if (isCancelled()) throw CancellationException("Batch cancelled")
                                    val wn = uniqueName(dir, "${sanitizeFileName(z.left.name.ifBlank { "zona_$zi" })}.wav")
                                    val pcm = AudioProcessor.extractZonePcm(
                                        z, sf, options.trimSilence, options.toMono, options.reverse, options.fadeMs, options.normalize
                                    )
                                    zos.putNextEntry(ZipEntry("$dir/$wn"))
                                    AudioProcessor.writeWavTo(zos, pcm.pcm, pcm.channels, pcm.rate, wavScratch)
                                    zos.closeEntry()
                                    exportedFiles++
                                }
                            }
                            ExportFormat.DWB -> {
                                val fn = uniqueName(dir, "$baseName.dwb")
                                val entries = listOf(u.displayName to u.zones)
                                val dwbBytes = DwpWriter.makeDwb(entries, sf, options, isCancelled)
                                writeEntry("$dir/$fn", dwbBytes)
                            }
                        }
                    }
                    onProgress(i + 1, total, "✓ ${item.displayName} (${units.size} instrumentos)")
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    onProgress(i + 1, total, "✗ ${item.displayName}: ${e.message}")
                } finally {
                    loadedSf?.close()
                    tmpBacking?.delete()
                }
            }
        }
        return exportedFiles
    }
}
