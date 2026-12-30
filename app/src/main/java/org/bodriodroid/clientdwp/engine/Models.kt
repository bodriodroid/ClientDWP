package org.bodriodroid.clientdwp.engine

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile

data class Sf2Preset(
    val index: Int,
    val name: String,
    val program: Int,
    val bank: Int,
    val bag: Int
)

data class Sf2Bag(val gen: Int, val mod: Int)

data class Sf2Gen(
    val op: Int,
    val amt: Int,
    val lo: Int,
    val hi: Int
)

data class Sf2Instrument(
    val index: Int,
    val name: String,
    val bag: Int
)

data class Sf2Sample(
    val index: Int,
    val name: String,
    val start: Int,
    val end: Int,
    val loopStart: Int,
    val loopEnd: Int,
    val rate: Int,
    val root: Int,
    val corr: Int,
    val link: Int,
    val type: Int
)

data class Sf2Zone(
    val sample: Sf2Sample,
    val left: Sf2Sample,
    val right: Sf2Sample?,
    val moduleName: String,
    val keyLow: Int,
    val keyHigh: Int,
    val velLow: Int,
    val velHigh: Int,
    val root: Int,
    val coarse: Int,
    val fine: Int,
    val attenDb: Float,
    val pan: Float,
    val loopMode: Int, // 0=none, 1=continuous, 3=until release
    val startOff: Int,
    val endOff: Int,
    val loopStartOff: Int,
    val loopEndOff: Int,
    val attack: Float,   // seconds, -1 = default
    val decay: Float,    // seconds, -1 = default
    val sustain: Float,  // linear 0..1, -1 = default
    val release: Float   // seconds, -1 = default
)

interface SampleSource : Closeable {
    val sizeBytes: Long
    fun readSampleInt16(smplOffset: Long, sampleIndex: Int): Short
    fun readSamplesInt16(smplOffset: Long, startSample: Int, count: Int, dst: ShortArray, dstOffset: Int = 0): Int
    override fun close() {}
}

class ByteArraySampleSource(val bytes: ByteArray) : SampleSource {
    override val sizeBytes: Long get() = bytes.size.toLong()

    override fun readSampleInt16(smplOffset: Long, sampleIndex: Int): Short {
        val byteIndex = smplOffset + sampleIndex.toLong() * 2L
        if (byteIndex < 0L || byteIndex + 1L >= bytes.size) return 0
        val idx = byteIndex.toInt()
        return ((bytes[idx].toInt() and 0xFF) or (bytes[idx + 1].toInt() shl 8)).toShort()
    }

    override fun readSamplesInt16(
        smplOffset: Long,
        startSample: Int,
        count: Int,
        dst: ShortArray,
        dstOffset: Int
    ): Int {
        if (count <= 0) return 0
        val base = smplOffset + startSample.toLong() * 2L
        if (base < 0L || base >= bytes.size) return 0
        val maxSamples = ((bytes.size - base) / 2L).toInt().coerceAtLeast(0)
        val n = count.coerceAtMost(maxSamples).coerceAtMost(dst.size - dstOffset)
        var bi = base.toInt()
        for (i in 0 until n) {
            val lo = bytes[bi].toInt() and 0xFF
            val hi = bytes[bi + 1].toInt() shl 8
            dst[dstOffset + i] = (lo or hi).toShort()
            bi += 2
        }
        return n
    }
}

class FileSampleSource(val file: File) : SampleSource {
    private val raf = RandomAccessFile(file, "r")
    override val sizeBytes: Long = file.length()
    private val singleBuf = ByteArray(2)
    private var ioBuf = ByteArray(64 * 1024)
    @Volatile private var closed = false

    @Synchronized
    override fun readSampleInt16(smplOffset: Long, sampleIndex: Int): Short {
        if (closed) return 0
        val byteIndex = smplOffset + sampleIndex.toLong() * 2L
        if (byteIndex < 0L || byteIndex + 1L >= sizeBytes) return 0
        return try {
            raf.seek(byteIndex)
            val r = raf.read(singleBuf, 0, 2)
            if (r < 2) 0 else ((singleBuf[0].toInt() and 0xFF) or (singleBuf[1].toInt() shl 8)).toShort()
        } catch (_: Exception) {
            0
        }
    }

    @Synchronized
    override fun readSamplesInt16(
        smplOffset: Long,
        startSample: Int,
        count: Int,
        dst: ShortArray,
        dstOffset: Int
    ): Int {
        if (closed || count <= 0) return 0
        val base = smplOffset + startSample.toLong() * 2L
        if (base < 0L || base >= sizeBytes) return 0
        val maxSamples = ((sizeBytes - base) / 2L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt().coerceAtLeast(0)
        val n = count.coerceAtMost(maxSamples).coerceAtMost(dst.size - dstOffset)
        if (n <= 0) return 0
        return try {
            raf.seek(base)
            var remaining = n
            var outPos = dstOffset
            while (remaining > 0) {
                val chunkSamples = remaining.coerceAtMost(ioBuf.size / 2)
                val chunkBytes = chunkSamples * 2
                var readTotal = 0
                while (readTotal < chunkBytes) {
                    val r = raf.read(ioBuf, readTotal, chunkBytes - readTotal)
                    if (r < 0) break
                    readTotal += r
                }
                val gotSamples = readTotal / 2
                if (gotSamples <= 0) break
                var bi = 0
                for (i in 0 until gotSamples) {
                    val lo = ioBuf[bi].toInt() and 0xFF
                    val hi = ioBuf[bi + 1].toInt() shl 8
                    dst[outPos + i] = (lo or hi).toShort()
                    bi += 2
                }
                outPos += gotSamples
                remaining -= gotSamples
            }
            outPos - dstOffset
        } catch (_: Exception) {
            0
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try {
            raf.close()
        } catch (_: Exception) {
        }
    }
}

class Sf2Data(
    private val source: SampleSource,
    val fileName: String,
    val smplOffset: Long,
    val smplSize: Long,
    val presets: List<Sf2Preset>,
    val pbags: List<Sf2Bag>,
    val pgens: List<Sf2Gen>,
    val instruments: List<Sf2Instrument>,
    val ibags: List<Sf2Bag>,
    val igens: List<Sf2Gen>,
    val samples: List<Sf2Sample>
) : Closeable {
    /** O(1) lookup from preset.index to list position in [presets]. */
    val presetPosByIndex: Map<Int, Int> = HashMap<Int, Int>(presets.size * 2).apply {
        presets.forEachIndexed { pos, p -> put(p.index, pos) }
    }

    fun readSampleInt16(sampleIndex: Int): Short =
        source.readSampleInt16(smplOffset, sampleIndex)

    fun readSamplesInt16(startSample: Int, count: Int, dst: ShortArray, dstOffset: Int = 0): Int =
        source.readSamplesInt16(smplOffset, startSample, count, dst, dstOffset)

    val sizeBytes: Long get() = source.sizeBytes
    val isDiskBacked: Boolean get() = source is FileSampleSource

    override fun close() {
        source.close()
    }
}

data class PresetSummary(
    val preset: Sf2Preset,
    val displayName: String,
    val moduleName: String,
    val folderName: String,
    val hasCustomFolder: Boolean = false,
    val isFavorite: Boolean = false,
    val zoneCount: Int,
    val isDrum: Boolean,
    val category: String
)

enum class PresetFilter {
    ALL, MELODIC, DRUMS, FAVORITES
}

data class DwpZone(
    val name: String,
    val root: Int,
    val keyLow: Int,
    val keyHigh: Int,
    val velLow: Int,
    val velHigh: Int,
    val frames: Int,
    val channels: Int,
    val rate: Float,
    val loopMode: Int,
    val loopStart: Int,
    val loopEnd: Int,
    val pcm: ShortArray?
)

data class DwpInspectionResult(
    val fileName: String,
    val instrumentName: String,
    val headerCount: Int,
    val zones: List<DwpZone>
)

data class MidiNoteEvent(
    val timeSec: Double,
    val note: Int,
    val velocity: Int,
    val channel: Int
)

data class MidiFileInfo(
    val fileName: String,
    val format: Int,
    val tracks: Int,
    val division: Int,
    val durationSec: Double,
    val notes: List<MidiNoteEvent>
)

enum class ExportFormat(val extension: String) {
    DWP("dwp"),
    DWB("dwb"),
    SF2("sf2"),
    SFZ("sfz"),
    WAV("wav")
}

enum class SourceFormat(val badge: String) {
    SF2("SF2"),
    SF3("SF3"),
    SFZ("SFZ"),
    NKI("NKI"),
    AKAI_ISO("ISO"),
    ZIP("ZIP")
}

data class SelectableSourceItem(
    val id: String,
    val displayName: String,
    val relativePath: String,
    val format: SourceFormat,
    val sizeBytes: Long = 0L,
    val selected: Boolean = true,
    val isProgramInsideIso: Boolean = false,
    val isoProgramIndex: Int = -1
)

enum class NamePattern {
    BANK_PROG_NAME,
    NAME,
    PROG_NAME,
    BANK_NAME
}

enum class FolderMode {
    PER_INSTRUMENT,
    PER_SF2_MODULE,
    PER_GM_CATEGORY
}

/**
 * How exported instruments are separated inside the ZIP:
 * - [PRESET]: one instrument per SF2 preset (classic behaviour).
 * - [SF2_MODULE]: each SF2 instrument (submodule) inside a preset becomes its
 *   own separate instrument, named after the submodule.
 * - [GM_XG_MODULE]: one instrument per preset, separated into GM / XG / GS
 *   module folders by bank and category.
 */
enum class SplitMode {
    PRESET,
    SF2_MODULE,
    GM_XG_MODULE
}

enum class AppLanguage(val code: String, val label: String) {
    ES("es", "Español"),
    EN("en", "English"),
    PT("pt", "Português")
}

data class ConversionOptions(
    val format: ExportFormat = ExportFormat.DWP,
    val mergeDrums: Boolean = true,
    val useGmNames: Boolean = true,
    val skipEmpty: Boolean = true,
    val includeReadme: Boolean = true,
    val wrapInRootFolder: Boolean = false,
    val folderMode: FolderMode = FolderMode.PER_INSTRUMENT,
    val splitMode: SplitMode = SplitMode.PRESET,
    val namePattern: NamePattern = NamePattern.BANK_PROG_NAME,
    val transpose: Int = 0,
    val gainDb: Float = 0f,
    val normalize: Boolean = false,
    val trimSilence: Boolean = false,
    val toMono: Boolean = false,
    val reverse: Boolean = false,
    val fadeMs: Int = 0,
    val fastMode: Boolean = true
)

data class FolderPreview(
    val folderPath: String,
    val files: List<String>,
    val zoneCount: Int,
    val isDrum: Boolean,
    val estimatedBytes: Long = 0L,
    val isCustom: Boolean = false
)

data class ProcessedPcm(
    val pcm: ShortArray,
    val channels: Int,
    val rate: Int,
    val start: Int,
    val frames: Int
)

data class QueuedSf2(
    val fileName: String,
    val uriString: String
)

fun sanitizeFileName(raw: String, fallback: String = "instrumento"): String {
    val cleaned = raw
        .replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "_")
        .replace(Regex("""\s+"""), " ")
        .trim()
        .trimEnd('.')
    return if (cleaned.isEmpty()) fallback else cleaned
}

fun sanitizeFolderName(raw: String, fallback: String = "Instrument"): String {
    val cleaned = raw
        .replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "_")
        .replace("·", "-")
        .replace(Regex("""\s+"""), " ")
        .trim()
        .trimEnd('.')
    return if (cleaned.isEmpty()) fallback else cleaned
}
