package org.bodriodroid.clientdwp.engine

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * Abstraction over a sample folder (Android SAF tree, ZIP archive, or local directory)
 * used by [SfzParser] and [NkiParser].
 */
interface SampleFileResolver {
    /** Lists relative paths (using `/`) of all files accessible under this root. */
    fun listFiles(): List<String>

    /** Opens a stream to [relativePath] (normalized with `/`, matched case-insensitively). */
    fun openStream(relativePath: String): InputStream?

    /** Utility: normalizes Windows backslashes, leading `./`, and redundant slashes. */
    companion object {
        fun normalize(path: String): String {
            val cleaned = path.trim()
                .replace('\\', '/')
                .trimStart('/')
                .split('/')
                .filter { it.isNotEmpty() && it != "." }
            val stack = ArrayDeque<String>()
            for (seg in cleaned) {
                if (seg == "..") {
                    if (stack.isNotEmpty()) stack.removeLast()
                } else {
                    stack.addLast(seg)
                }
            }
            return stack.joinToString("/")
        }
    }
}

class LocalDirResolver(private val rootDir: File) : SampleFileResolver {
    private val index: Map<String, File> by lazy {
        val map = HashMap<String, File>()
        rootDir.walkTopDown().filter { it.isFile }.forEach { f ->
            val rel = SampleFileResolver.normalize(f.relativeTo(rootDir).path)
            map[rel.lowercase()] = f
        }
        map
    }

    override fun listFiles(): List<String> = index.values.map {
        SampleFileResolver.normalize(it.relativeTo(rootDir).path)
    }.sorted()

    override fun openStream(relativePath: String): InputStream? {
        val norm = SampleFileResolver.normalize(relativePath).lowercase()
        index[norm]?.let { return it.inputStream() }
        // Fallback: match by filename if folder prefix differed slightly
        val fileName = norm.substringAfterLast('/')
        return index.entries.firstOrNull { it.key.substringAfterLast('/') == fileName }?.value?.inputStream()
    }
}

class ZipFileResolver(private val zipFile: ZipFile) : SampleFileResolver {
    private val entriesMap: Map<String, java.util.zip.ZipEntry> by lazy {
        val map = LinkedHashMap<String, java.util.zip.ZipEntry>()
        val en = zipFile.entries()
        while (en.hasMoreElements()) {
            val e = en.nextElement()
            if (!e.isDirectory) {
                val norm = SampleFileResolver.normalize(e.name)
                map[norm.lowercase()] = e
            }
        }
        map
    }

    override fun listFiles(): List<String> = entriesMap.values.map { SampleFileResolver.normalize(it.name) }

    override fun openStream(relativePath: String): InputStream? {
        val norm = SampleFileResolver.normalize(relativePath).lowercase()
        entriesMap[norm]?.let { return zipFile.getInputStream(it) }
        val fileName = norm.substringAfterLast('/')
        return entriesMap.entries.firstOrNull { it.key.substringAfterLast('/') == fileName }
            ?.let { zipFile.getInputStream(it.value) }
    }
}

/**
 * Indexes an Android SAF `OpenDocumentTree` folder once for fast O(1) case-insensitive
 * lookup of WAV / SFZ / NKI / SF2 / SF3 files without broad storage permissions.
 */
class SafTreeResolver(
    private val context: Context,
    private val treeUri: Uri
) : SampleFileResolver {
    private data class SafEntry(val relPath: String, val docUri: Uri, val sizeBytes: Long)

    private val entries: List<SafEntry> by lazy {
        val out = ArrayList<SafEntry>()
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val resolver = context.contentResolver

        fun walk(parentDocId: String, prefix: String) {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
            resolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE
                ),
                null,
                null,
                null
            )?.use { c ->
                val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                while (c.moveToNext()) {
                    val childId = c.getString(idIdx) ?: continue
                    val name = c.getString(nameIdx) ?: continue
                    val mime = c.getString(mimeIdx).orEmpty()
                    val rel = if (prefix.isEmpty()) name else "$prefix/$name"
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        walk(childId, rel)
                    } else {
                        val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else 0L
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                        out.add(SafEntry(SampleFileResolver.normalize(rel), docUri, size))
                    }
                }
            }
        }

        walk(rootDocId, "")
        out
    }

    private val byLowerPath: Map<String, SafEntry> by lazy {
        entries.associateBy { it.relPath.lowercase() }
    }

    override fun listFiles(): List<String> = entries.map { it.relPath }.sorted()

    fun sizeOf(relativePath: String): Long =
        byLowerPath[SampleFileResolver.normalize(relativePath).lowercase()]?.sizeBytes ?: 0L

    override fun openStream(relativePath: String): InputStream? {
        val norm = SampleFileResolver.normalize(relativePath).lowercase()
        val entry = byLowerPath[norm]
            ?: byLowerPath.entries.firstOrNull { it.key.substringAfterLast('/') == norm.substringAfterLast('/') }?.value
            ?: return null
        return context.contentResolver.openInputStream(entry.docUri)
    }
}

/**
 * Full SFZ parser (inspired by ConvertWithMoss) producing a genuine [Sf2Data] backed by
 * decoded WAV samples so SFZ instruments convert seamlessly to DWP, SF2, WAV, DWB, or Audition.
 */
object SfzParser {

    data class SfzRegion(
        val samplePath: String,
        val keyLow: Int = 0,
        val keyHigh: Int = 127,
        val root: Int = 60,
        val velLow: Int = 1,
        val velHigh: Int = 127,
        val volumeDb: Float = 0f,
        val pan: Float = 0f, // -1..1
        val tuneCents: Int = 0,
        val transpose: Int = 0,
        val loopMode: Int = 0, // 0=none, 1=continuous, 3=sustain
        val loopStart: Int = -1,
        val loopEnd: Int = -1,
        val offset: Int = 0,
        val end: Int = -1,
        val attack: Float = -1f,
        val decay: Float = -1f,
        val sustain: Float = -1f,
        val release: Float = -1f
    )

    private val NOTE_BASE = mapOf(
        "c" to 0, "d" to 2, "e" to 4, "f" to 5, "g" to 7, "a" to 9, "b" to 11
    )

    fun parseMidiNote(raw: String): Int? {
        val s = raw.trim()
        s.toIntOrNull()?.let { return it.coerceIn(0, 127) }
        val m = Regex("""^([a-gA-G])([#b]?)(-?\d)$""").matchEntire(s) ?: return null
        val base = NOTE_BASE[m.groupValues[1].lowercase()] ?: return null
        val acc = when (m.groupValues[2]) {
            "#" -> 1
            "b" -> -1
            else -> 0
        }
        val octave = m.groupValues[3].toIntOrNull() ?: return null
        return ((octave + 1) * 12 + base + acc).coerceIn(0, 127)
    }

    /** Parses SFZ opcodes into flat [SfzRegion] definitions (handles `<control>`, `<global>`, `<group>`, `<region>`, `#include`). */
    fun parseRegions(
        sfzText: String,
        baseDir: String = "",
        resolver: SampleFileResolver? = null,
        includeDepth: Int = 0
    ): List<SfzRegion> {
        val expanded = expandIncludes(sfzText, baseDir, resolver, includeDepth)
        val normalized = expanded
            .lineSequence()
            .map { line ->
                val idx = line.indexOf("//")
                if (idx >= 0) line.substring(0, idx) else line
            }
            .joinToString(" ")

        val headerRegex = Regex("""<(control|global|master|group|region|curve|effect)>""", RegexOption.IGNORE_CASE)
        val matches = headerRegex.findAll(normalized).toList()
        if (matches.isEmpty()) return emptyList()

        var defaultPath = ""
        val globalOps = HashMap<String, String>()
        val masterOps = HashMap<String, String>()
        val groupOps = HashMap<String, String>()
        val regions = ArrayList<SfzRegion>()

        fun parseOpcodes(body: String): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            // Handles values with spaces (e.g. sample=samples/Grand Piano C4.wav)
            val keyMatches = Regex("""([a-zA-Z_][a-zA-Z0-9_]*)=""").findAll(body).toList()
            for (i in keyMatches.indices) {
                val key = keyMatches[i].groupValues[1].lowercase()
                val valStart = keyMatches[i].range.last + 1
                val valEnd = if (i + 1 < keyMatches.size) keyMatches[i + 1].range.first else body.length
                val value = body.substring(valStart, valEnd).trim()
                out[key] = value
            }
            return out
        }

        fun buildRegion(ops: Map<String, String>): SfzRegion? {
            val rawSample = ops["sample"]?.takeIf { it.isNotBlank() } ?: return null
            val fullRel = if (defaultPath.isNotEmpty() && !rawSample.startsWith("/") && !rawSample.contains(":")) {
                SampleFileResolver.normalize("$defaultPath/$rawSample")
            } else {
                SampleFileResolver.normalize(rawSample)
            }
            val keySingle = ops["key"]?.let { parseMidiNote(it) }
            val lo = ops["lokey"]?.let { parseMidiNote(it) } ?: keySingle ?: 0
            val hi = ops["hikey"]?.let { parseMidiNote(it) } ?: keySingle ?: 127
            val root = ops["pitch_keycenter"]?.let { parseMidiNote(it) } ?: keySingle ?: lo
            val vLo = ops["lovel"]?.toIntOrNull()?.coerceIn(0, 127) ?: 1
            val vHi = ops["hivel"]?.toIntOrNull()?.coerceIn(0, 127) ?: 127
            val vol = ops["volume"]?.toFloatOrNull() ?: 0f
            val pan = (ops["pan"]?.toFloatOrNull() ?: 0f) / 100f
            val tune = ops["tune"]?.toIntOrNull() ?: 0
            val transpose = ops["transpose"]?.toIntOrNull() ?: 0
            val loopMode = when (ops["loop_mode"]?.lowercase()) {
                "loop_continuous" -> 1
                "loop_sustain" -> 3
                "no_loop", "one_shot" -> 0
                else -> if (ops.containsKey("loop_start") && ops.containsKey("loop_end")) 1 else 0
            }
            return SfzRegion(
                samplePath = fullRel,
                keyLow = minOf(lo, hi),
                keyHigh = maxOf(lo, hi),
                root = root,
                velLow = minOf(vLo, vHi),
                velHigh = maxOf(vLo, vHi),
                volumeDb = vol,
                pan = pan.coerceIn(-1f, 1f),
                tuneCents = tune,
                transpose = transpose,
                loopMode = loopMode,
                loopStart = ops["loop_start"]?.toIntOrNull() ?: -1,
                loopEnd = ops["loop_end"]?.toIntOrNull() ?: -1,
                offset = ops["offset"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
                end = ops["end"]?.toIntOrNull() ?: -1,
                attack = ops["ampeg_attack"]?.toFloatOrNull() ?: -1f,
                decay = ops["ampeg_decay"]?.toFloatOrNull() ?: -1f,
                sustain = ops["ampeg_sustain"]?.toFloatOrNull()?.let { (it / 100f).coerceIn(0f, 1f) } ?: -1f,
                release = ops["ampeg_release"]?.toFloatOrNull() ?: -1f
            )
        }

        for (i in matches.indices) {
            val tag = matches[i].groupValues[1].lowercase()
            val start = matches[i].range.last + 1
            val end = if (i + 1 < matches.size) matches[i + 1].range.first else normalized.length
            val ops = parseOpcodes(normalized.substring(start, end))
            when (tag) {
                "control" -> {
                    ops["default_path"]?.let { defaultPath = SampleFileResolver.normalize(it) }
                }
                "global" -> {
                    globalOps.clear()
                    globalOps.putAll(ops)
                }
                "master" -> {
                    masterOps.clear()
                    masterOps.putAll(ops)
                }
                "group" -> {
                    groupOps.clear()
                    groupOps.putAll(ops)
                }
                "region" -> {
                    val merged = HashMap<String, String>(globalOps.size + masterOps.size + groupOps.size + ops.size)
                    merged.putAll(globalOps)
                    merged.putAll(masterOps)
                    merged.putAll(groupOps)
                    merged.putAll(ops)
                    buildRegion(merged)?.let { regions.add(it) }
                }
            }
        }
        return regions
    }

    private fun expandIncludes(
        text: String,
        baseDir: String,
        resolver: SampleFileResolver?,
        depth: Int
    ): String {
        if (resolver == null || depth > 3 || !text.contains("#include", ignoreCase = true)) return text
        val regex = Regex("""#include\s+"([^"]+)"""", RegexOption.IGNORE_CASE)
        return regex.replace(text) { m ->
            val incPath = SampleFileResolver.normalize(
                if (baseDir.isEmpty()) m.groupValues[1] else "$baseDir/${m.groupValues[1]}"
            )
            val bytes = resolver.openStream(incPath)?.use { it.readBytes() } ?: return@replace ""
            expandIncludes(String(bytes, Charsets.UTF_8), incPath.substringBeforeLast('/', ""), resolver, depth + 1)
        }
    }

    /** Loads an SFZ file + referenced WAVs from [resolver] into a full [Sf2Data]. */
    fun loadSfzAsSf2(
        sfzRelativePath: String,
        resolver: SampleFileResolver,
        displayName: String = sfzRelativePath.substringAfterLast('/').substringBeforeLast('.'),
        isCancelled: () -> Boolean = { false }
    ): Sf2Data {
        val normSfz = SampleFileResolver.normalize(sfzRelativePath)
        val baseDir = normSfz.substringBeforeLast('/', "")
        val sfzBytes = resolver.openStream(normSfz)?.use { it.readBytes() }
            ?: throw IllegalStateException("No se pudo abrir $sfzRelativePath")
        val regions = parseRegions(String(sfzBytes, Charsets.UTF_8), baseDir, resolver)
        if (regions.isEmpty()) {
            throw IllegalStateException("El archivo SFZ no contiene regiones (<region>) válidas")
        }

        val smplOut = ByteArrayOutputStream()
        val samples = ArrayList<Sf2Sample>()
        val ibags = ArrayList<Sf2Bag>()
        val igens = ArrayList<Sf2Gen>()
        val decodedCache = HashMap<String, Pair<Int, Int?>>() // path -> (leftSampleIdx, rightSampleIdx?)
        val wavMetaCache = HashMap<String, WavDecoder.DecodedWav>()
        var sampleCursor = 0

        fun appendMonoPcm(pcm: ShortArray, name: String, rate: Int, root: Int, ls: Int, le: Int, link: Int, type: Int): Int {
            val start = sampleCursor
            val raw = ByteArray(pcm.size * 2)
            var bi = 0
            for (v in pcm) {
                val sv = v.toInt()
                raw[bi++] = (sv and 0xFF).toByte()
                raw[bi++] = ((sv shr 8) and 0xFF).toByte()
            }
            smplOut.write(raw)
            smplOut.write(ByteArray(46 * 2))
            val end = start + pcm.size
            sampleCursor = end + 46
            val idx = samples.size
            val sLs = if (ls >= 0) (start + ls.coerceIn(0, pcm.size)) else start
            val sLe = if (le > ls && le >= 0) (start + le.coerceIn(0, pcm.size)) else sLs
            samples.add(
                Sf2Sample(
                    index = idx,
                    name = name.take(19),
                    start = start,
                    end = end,
                    loopStart = sLs,
                    loopEnd = sLe,
                    rate = rate.coerceAtLeast(1000),
                    root = root.coerceIn(0, 127),
                    corr = 0,
                    link = link,
                    type = type
                )
            )
            return idx
        }

        for (r in regions) {
            if (isCancelled()) throw java.util.concurrent.CancellationException("SFZ load cancelled")
            val candidatePath = if (baseDir.isNotEmpty() && !r.samplePath.startsWith("$baseDir/")) {
                val withBase = SampleFileResolver.normalize("$baseDir/${r.samplePath}")
                withBase
            } else r.samplePath

            val cacheKey = candidatePath.lowercase()
            val wav = wavMetaCache[cacheKey] ?: run {
                val stream = resolver.openStream(candidatePath)
                    ?: resolver.openStream(r.samplePath)
                    ?: return@run null
                stream.use {
                    try {
                        WavDecoder.decode(it).also { d -> wavMetaCache[cacheKey] = d }
                    } catch (_: Exception) {
                        null
                    }
                }
            } ?: continue

            val (lIdx, rIdx) = decodedCache[cacheKey] ?: run {
                val baseName = r.samplePath.substringAfterLast('/').substringBeforeLast('.').take(17)
                val effLs = if (r.loopStart >= 0) r.loopStart else wav.loopStart
                val effLe = if (r.loopEnd >= 0) r.loopEnd else wav.loopEnd
                val effRoot = if (r.root in 0..127) r.root else (wav.unityNote ?: 60)
                if (wav.right != null) {
                    val li = samples.size
                    val ri = li + 1
                    val sL = appendMonoPcm(wav.left, "${baseName}L", wav.sampleRate, effRoot, effLs, effLe, ri, 2)
                    val sR = appendMonoPcm(wav.right, "${baseName}R", wav.sampleRate, effRoot, effLs, effLe, li, 4)
                    (sL to sR).also { decodedCache[cacheKey] = it }
                } else {
                    val sM = appendMonoPcm(wav.left, baseName, wav.sampleRate, effRoot, effLs, effLe, 0, 1)
                    (sM to null).also { decodedCache[cacheKey] = it }
                }
            }

            fun addZoneForSample(sampleIdx: Int, panVal: Int) {
                ibags.add(Sf2Bag(igens.size, 0))
                igens.add(Sf2Gen(43, 0, r.keyLow, r.keyHigh))
                igens.add(Sf2Gen(44, 0, r.velLow, r.velHigh))
                igens.add(Sf2Gen(58, r.root, 0, 0))
                if (r.transpose != 0) igens.add(Sf2Gen(51, r.transpose, 0, 0))
                if (r.tuneCents != 0) igens.add(Sf2Gen(52, r.tuneCents, 0, 0))
                if (panVal != 0) igens.add(Sf2Gen(17, panVal.coerceIn(-500, 500), 0, 0))
                if (abs(r.volumeDb) > 0.01f && r.volumeDb < 0f) {
                    igens.add(Sf2Gen(48, (-r.volumeDb * 10f).roundToInt().coerceIn(0, 1440), 0, 0))
                }
                if (r.offset > 0) {
                    igens.add(Sf2Gen(0, r.offset and 0x7FFF, 0, 0))
                    if (r.offset >= 32768) igens.add(Sf2Gen(4, r.offset / 32768, 0, 0))
                }
                if (r.attack > 0f) {
                    igens.add(Sf2Gen(34, (1200.0 * log10(r.attack.toDouble()) / log10(2.0)).roundToInt().coerceIn(-12000, 8000), 0, 0))
                }
                if (r.decay > 0f) {
                    igens.add(Sf2Gen(36, (1200.0 * log10(r.decay.toDouble()) / log10(2.0)).roundToInt().coerceIn(-12000, 8000), 0, 0))
                }
                if (r.sustain >= 0f) {
                    igens.add(Sf2Gen(37, (-200.0 * log10(r.sustain.toDouble().coerceIn(0.001, 1.0))).roundToInt().coerceIn(0, 1000), 0, 0))
                }
                if (r.release > 0f) {
                    igens.add(Sf2Gen(38, (1200.0 * log10(r.release.toDouble()) / log10(2.0)).roundToInt().coerceIn(-12000, 8000), 0, 0))
                }
                val effLoop = if (r.loopMode != 0 || (r.loopEnd > r.loopStart && r.loopStart >= 0) || (wav.loopEnd > wav.loopStart && wav.loopStart >= 0)) {
                    if (r.loopMode == 3) 3 else 1
                } else 0
                igens.add(Sf2Gen(54, effLoop, 0, 0))
                igens.add(Sf2Gen(53, sampleIdx, 0, 0))
            }

            if (rIdx != null) {
                addZoneForSample(lIdx, -500)
                addZoneForSample(rIdx, 500)
            } else {
                addZoneForSample(lIdx, (r.pan * 500f).roundToInt())
            }
        }

        if (samples.isEmpty()) {
            throw IllegalStateException("No se encontraron samples WAV compatibles para $displayName. Concede acceso a la carpeta que contiene los .wav.")
        }

        samples.add(Sf2Sample(samples.size, "EOS", sampleCursor, sampleCursor, sampleCursor, sampleCursor, 44100, 60, 0, 0, 0))
        ibags.add(Sf2Bag(igens.size, 0))
        igens.add(Sf2Gen(0, 0, 0, 0))

        val isDrum = displayName.contains("drum", true) ||
            displayName.contains("kit", true) ||
            displayName.contains("perc", true)
        val bank = if (isDrum) 128 else 0
        val preset = Sf2Preset(0, displayName.take(19), 0, bank, 0)
        val eop = Sf2Preset(1, "EOP", 0, 0, 1)
        val inst = Sf2Instrument(0, displayName.take(19), 0)
        val eoi = Sf2Instrument(1, "EOI", ibags.size - 1)
        val smplBytes = smplOut.toByteArray()

        return Sf2Data(
            source = ByteArraySampleSource(smplBytes),
            fileName = "${displayName.take(32)}.sfz",
            smplOffset = 0L,
            smplSize = smplBytes.size.toLong(),
            presets = listOf(preset, eop),
            pbags = listOf(Sf2Bag(0, 0), Sf2Bag(1, 0)),
            pgens = listOf(Sf2Gen(41, 0, 0, 0), Sf2Gen(0, 0, 0, 0)),
            instruments = listOf(inst, eoi),
            ibags = ibags,
            igens = igens,
            samples = samples
        )
    }
}
