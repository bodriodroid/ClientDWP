package org.bodriodroid.clientdwp.engine

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Inflater
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.roundToInt

/**
 * Kontakt `.nki` parser modeled after ConvertWithMoss's Kontakt compatibility scope:
 * - Reads uncompressed XML and zlib-compressed Kontakt 1–4.1 instruments, mapping groups,
 *   zones, key/velocity ranges, root keys, loop points, tuning, volume, pan, and external WAVs.
 * - Detects encrypted/proprietary Kontakt 4.2–8 containers (`hsin`, `NIKS`, `NICNT`, NCW monoliths)
 *   and reports an honest diagnostic explaining why they cannot be decrypted.
 */
object NkiParser {

    sealed class FormatDetection {
        data class ReadableXml(val xmlBytes: ByteArray, val versionLabel: String) : FormatDetection()
        data class UnsupportedModern(val reason: String) : FormatDetection()
    }

    fun detect(bytes: ByteArray): FormatDetection {
        if (bytes.size < 16) {
            return FormatDetection.UnsupportedModern("Archivo NKI demasiado pequeño o vacío.")
        }
        val headAscii = String(bytes, 0, bytes.size.coerceAtMost(64), Charsets.ISO_8859_1)

        // Direct plain XML Kontakt patch
        if (headAscii.trimStart().startsWith("<?xml") ||
            headAscii.contains("<K4_Instrument") ||
            headAscii.contains("<Bank")
        ) {
            return FormatDetection.ReadableXml(bytes, "Kontakt XML")
        }

        // Known Kontakt 4.2–8 / proprietary encrypted monolith headers
        if (headAscii.contains("hsin") || headAscii.contains("NIKS") || headAscii.contains("NICNT")) {
            return FormatDetection.UnsupportedModern(
                "Formato Kontakt 4.2–8 / contenedor propietario cifrado (no descifrable, igual que en ConvertWithMoss). Exporta los samples a SFZ o WAV desde Kontakt."
            )
        }

        // Scan for embedded zlib stream (0x78 0x9C, 0x78 0xDA, 0x78 0x01) used in Kontakt 1–4.1
        val scanLimit = bytes.size.coerceAtMost(256 * 1024)
        for (i in 0 until scanLimit - 2) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = bytes[i + 1].toInt() and 0xFF
            if (b0 == 0x78 && (b1 == 0x9C || b1 == 0xDA || b1 == 0x01)) {
                val inflated = tryInflate(bytes, i)
                if (inflated != null) {
                    val sample = String(inflated, 0, inflated.size.coerceAtMost(512), Charsets.UTF_8)
                    if (sample.contains("<") &&
                        (sample.contains("K4_") || sample.contains("Group") || sample.contains("Zone") || sample.contains("xml"))
                    ) {
                        return FormatDetection.ReadableXml(inflated, "Kontakt 1–4.1 (zlib XML)")
                    }
                }
            }
        }

        return FormatDetection.UnsupportedModern(
            "Este archivo .nki usa un formato binario o cifrado de Kontakt no compatible. Solo Kontakt 1–4.1 sin cifrar (XML/zlib) es legible."
        )
    }

    private fun tryInflate(data: ByteArray, offset: Int): ByteArray? {
        val inflater = Inflater()
        return try {
            inflater.setInput(data, offset, data.size - offset)
            val out = ByteArrayOutputStream(data.size.coerceAtLeast(1024))
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (!inflater.finished() && total < 24 * 1024 * 1024) {
                val count = inflater.inflate(buf)
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                }
                out.write(buf, 0, count)
                total += count
            }
            if (total > 32) out.toByteArray() else null
        } catch (_: Exception) {
            null
        } finally {
            inflater.end()
        }
    }

    /** Loads a Kontakt 1–4.1 `.nki` file resolving referenced WAV samples from [resolver]. */
    fun loadNkiAsSf2(
        nkiBytes: ByteArray,
        displayName: String,
        resolver: SampleFileResolver,
        isCancelled: () -> Boolean = { false }
    ): Sf2Data {
        val xmlBytes = when (val det = detect(nkiBytes)) {
            is FormatDetection.ReadableXml -> det.xmlBytes
            is FormatDetection.UnsupportedModern -> throw IllegalStateException(det.reason)
        }

        // Parse XML safely with XXE disabled
        val dbf = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            isExpandEntityReferences = false
            try { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) } catch (_: Exception) {}
            try { setFeature("http://xml.org/sax/features/external-general-entities", false) } catch (_: Exception) {}
            try { setFeature("http://xml.org/sax/features/external-parameter-entities", false) } catch (_: Exception) {}
        }
        val doc = dbf.newDocumentBuilder().parse(ByteArrayInputStream(xmlBytes))
        val rootElem = doc.documentElement

        val zoneNodes = rootElem.getElementsByTagName("Zone")
        if (zoneNodes.length == 0) {
            throw IllegalStateException("El XML del archivo NKI no contiene nodos <Zone>.")
        }

        val smplOut = ByteArrayOutputStream()
        val samples = ArrayList<Sf2Sample>()
        val ibags = ArrayList<Sf2Bag>()
        val igens = ArrayList<Sf2Gen>()
        val decodedCache = HashMap<String, Pair<Int, Int?>>()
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
            val sLs = if (ls >= 0) start + ls.coerceIn(0, pcm.size) else start
            val sLe = if (le > ls && le >= 0) start + le.coerceIn(0, pcm.size) else sLs
            samples.add(Sf2Sample(idx, name.take(19), start, end, sLs, sLe, rate.coerceAtLeast(1000), root.coerceIn(0, 127), 0, link, type))
            return idx
        }

        fun attrOrChild(el: Element, key: String): String? {
            if (el.hasAttribute(key)) return el.getAttribute(key).trim()
            val nl = el.getElementsByTagName(key)
            if (nl.length > 0) return nl.item(0).textContent?.trim()
            // Kontakt Value tag pattern: <Value name="key" value="..."/>
            val values = el.getElementsByTagName("Value")
            for (i in 0 until values.length) {
                val n = values.item(i)
                if (n is Element && n.getAttribute("name").equals(key, ignoreCase = true)) {
                    return n.getAttribute("value").trim()
                }
            }
            return null
        }

        for (i in 0 until zoneNodes.length) {
            if (isCancelled()) throw java.util.concurrent.CancellationException("NKI load cancelled")
            val node = zoneNodes.item(i)
            if (node.nodeType != Node.ELEMENT_NODE) continue
            val el = node as Element

            val fileRef = attrOrChild(el, "file")
                ?: attrOrChild(el, "filename")
                ?: attrOrChild(el, "File")
                ?: continue
            if (fileRef.isBlank()) continue

            val keyLo = attrOrChild(el, "lowKey")?.toIntOrNull()?.coerceIn(0, 127)
                ?: attrOrChild(el, "lokey")?.toIntOrNull()?.coerceIn(0, 127) ?: 0
            val keyHi = attrOrChild(el, "highKey")?.toIntOrNull()?.coerceIn(keyLo, 127)
                ?: attrOrChild(el, "hikey")?.toIntOrNull()?.coerceIn(keyLo, 127) ?: 127
            val velLo = attrOrChild(el, "lowVelocity")?.toIntOrNull()?.coerceIn(0, 127)
                ?: attrOrChild(el, "lovel")?.toIntOrNull()?.coerceIn(0, 127) ?: 1
            val velHi = attrOrChild(el, "highVelocity")?.toIntOrNull()?.coerceIn(velLo, 127)
                ?: attrOrChild(el, "hivel")?.toIntOrNull()?.coerceIn(velLo, 127) ?: 127
            val rootKey = attrOrChild(el, "rootKey")?.toIntOrNull()?.coerceIn(0, 127) ?: keyLo
            val tuneCents = attrOrChild(el, "tune")?.toFloatOrNull()?.roundToInt() ?: 0
            val volLin = attrOrChild(el, "volume")?.toFloatOrNull()
            val panVal = ((attrOrChild(el, "pan")?.toFloatOrNull() ?: 0f) * 500f).roundToInt().coerceIn(-500, 500)
            val loopStart = attrOrChild(el, "loopStart")?.toIntOrNull() ?: -1
            val loopEnd = attrOrChild(el, "loopEnd")?.toIntOrNull() ?: -1
            val hasLoop = loopEnd > loopStart && loopStart >= 0

            val cacheKey = SampleFileResolver.normalize(fileRef).lowercase()
            val (lIdx, rIdx) = decodedCache[cacheKey] ?: run {
                val wav = resolver.openStream(fileRef)?.use {
                    try { WavDecoder.decode(it) } catch (_: Exception) { null }
                } ?: return@run null
                val baseName = fileRef.replace('\\', '/').substringAfterLast('/').substringBeforeLast('.').take(17)
                val effLs = if (hasLoop) loopStart else wav.loopStart
                val effLe = if (hasLoop) loopEnd else wav.loopEnd
                if (wav.right != null) {
                    val li = samples.size
                    val ri = li + 1
                    val sL = appendMonoPcm(wav.left, "${baseName}L", wav.sampleRate, rootKey, effLs, effLe, ri, 2)
                    val sR = appendMonoPcm(wav.right, "${baseName}R", wav.sampleRate, rootKey, effLs, effLe, li, 4)
                    (sL to sR).also { decodedCache[cacheKey] = it }
                } else {
                    val sM = appendMonoPcm(wav.left, baseName, wav.sampleRate, rootKey, effLs, effLe, 0, 1)
                    (sM to null).also { decodedCache[cacheKey] = it }
                }
            } ?: continue

            fun addZone(sampleIdx: Int, pan: Int) {
                ibags.add(Sf2Bag(igens.size, 0))
                igens.add(Sf2Gen(43, 0, keyLo, keyHi))
                igens.add(Sf2Gen(44, 0, velLo, velHi))
                igens.add(Sf2Gen(58, rootKey, 0, 0))
                if (tuneCents != 0) igens.add(Sf2Gen(52, tuneCents.coerceIn(-50, 50), 0, 0))
                if (pan != 0) igens.add(Sf2Gen(17, pan, 0, 0))
                if (volLin != null && volLin in 0.001f..0.999f) {
                    val attenCb = (-200.0 * kotlin.math.log10(volLin.toDouble())).roundToInt().coerceIn(0, 1440)
                    igens.add(Sf2Gen(48, attenCb, 0, 0))
                }
                igens.add(Sf2Gen(54, if (hasLoop) 1 else 0, 0, 0))
                igens.add(Sf2Gen(53, sampleIdx, 0, 0))
            }

            if (rIdx != null) {
                addZone(lIdx, -500)
                addZone(rIdx, 500)
            } else {
                addZone(lIdx, panVal)
            }
        }

        if (samples.isEmpty()) {
            throw IllegalStateException(
                "No se encontraron los samples WAV referenciados por $displayName. Concede acceso a la carpeta de samples del NKI."
            )
        }

        samples.add(Sf2Sample(samples.size, "EOS", sampleCursor, sampleCursor, sampleCursor, sampleCursor, 44100, 60, 0, 0, 0))
        ibags.add(Sf2Bag(igens.size, 0))
        igens.add(Sf2Gen(0, 0, 0, 0))

        val cleanName = displayName.substringBeforeLast('.').take(19)
        val smplBytes = smplOut.toByteArray()
        return Sf2Data(
            source = ByteArraySampleSource(smplBytes),
            fileName = displayName,
            smplOffset = 0L,
            smplSize = smplBytes.size.toLong(),
            presets = listOf(Sf2Preset(0, cleanName, 0, 0, 0), Sf2Preset(1, "EOP", 0, 0, 1)),
            pbags = listOf(Sf2Bag(0, 0), Sf2Bag(1, 0)),
            pgens = listOf(Sf2Gen(41, 0, 0, 0), Sf2Gen(0, 0, 0, 0)),
            instruments = listOf(Sf2Instrument(0, cleanName, 0), Sf2Instrument(1, "EOI", ibags.size - 1)),
            ibags = ibags,
            igens = igens,
            samples = samples
        )
    }

    fun loadNkiFileAsSf2(nkiFile: File, resolver: SampleFileResolver): Sf2Data =
        loadNkiAsSf2(nkiFile.readBytes(), nkiFile.name, resolver)
}
