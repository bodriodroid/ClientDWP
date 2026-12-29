package org.bodriodroid.clientdwp.engine

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * Writes spec-compliant SoundFont 2 (.sf2) RIFF `sfbk` files from any parsed [Sf2Data]
 * or converted instrument entries (Akai ISO, SFZ, SF3, NKI, etc.).
 */
object Sf2Writer {

    private const val SAMPLE_PAD = 46

    fun writeSf2(
        dest: OutputStream,
        bankName: String,
        entries: List<Triple<String, Pair<Int, Int>, List<Sf2Zone>>>, // name, (bank, prog), zones
        sourceSf: Sf2Data,
        options: ConversionOptions = ConversionOptions(),
        isCancelled: () -> Boolean = { false }
    ) {
        val bytes = buildSf2Bytes(bankName, entries, sourceSf, options, isCancelled)
        dest.write(bytes)
    }

    fun buildSf2Bytes(
        bankName: String,
        entries: List<Triple<String, Pair<Int, Int>, List<Sf2Zone>>>,
        sourceSf: Sf2Data,
        options: ConversionOptions = ConversionOptions(),
        isCancelled: () -> Boolean = { false }
    ): ByteArray {
        val smplOut = ByteArrayOutputStream()
        val samplesMeta = ArrayList<Sf2Sample>()
        var sampleCursor = 0

        data class BuiltPreset(
            val name: String,
            val bank: Int,
            val program: Int,
            val instIdx: Int
        )
        data class BuiltInstZone(
            val sampleIdx: Int,
            val zone: Sf2Zone,
            val sampleStart: Int,
            val sampleEnd: Int,
            val loopStart: Int,
            val loopEnd: Int,
            val isStereoPairHalf: Boolean,
            val panOverride: Int?
        )

        val builtPresets = ArrayList<BuiltPreset>()
        val instNames = ArrayList<String>()
        val instZonesList = ArrayList<List<BuiltInstZone>>()

        fun appendPcm(pcm: ShortArray, name: String, rate: Int, root: Int, corr: Int, ls: Int, le: Int, link: Int, type: Int): Int {
            val start = sampleCursor
            val buf = ByteArray(pcm.size * 2)
            var bi = 0
            for (s in pcm) {
                val v = s.toInt()
                buf[bi++] = (v and 0xFF).toByte()
                buf[bi++] = ((v shr 8) and 0xFF).toByte()
            }
            smplOut.write(buf)
            val padBytes = ByteArray(SAMPLE_PAD * 2)
            smplOut.write(padBytes)
            val end = start + pcm.size
            sampleCursor = end + SAMPLE_PAD

            val idx = samplesMeta.size
            val safeLs = ls.coerceIn(start, end)
            val safeLe = le.coerceIn(safeLs, end)
            samplesMeta.add(
                Sf2Sample(
                    index = idx,
                    name = name.take(19),
                    start = start,
                    end = end,
                    loopStart = safeLs,
                    loopEnd = safeLe,
                    rate = rate.coerceAtLeast(1000),
                    root = root.coerceIn(0, 127),
                    corr = corr.coerceIn(-127, 127),
                    link = link,
                    type = type
                )
            )
            return idx
        }

        for ((rawName, bp, zones) in entries) {
            if (isCancelled()) throw java.util.concurrent.CancellationException("Export cancelled")
            if (zones.isEmpty()) continue
            val (bank, prog) = bp
            val izones = ArrayList<BuiltInstZone>()

            for (z in zones) {
                if (isCancelled()) throw java.util.concurrent.CancellationException("Export cancelled")
                val extracted = AudioProcessor.extractZonePcm(
                    z = z,
                    sf = sourceSf,
                    trimSilence = options.trimSilence,
                    toMono = options.toMono,
                    reverse = options.reverse,
                    fadeMs = options.fadeMs,
                    normalize = options.normalize
                )
                if (extracted.frames <= 0) continue
                val relLs = ((z.left.loopStart.toLong() + z.loopStartOff.toLong()) - extracted.start.toLong())
                    .coerceIn(0L, extracted.frames.toLong()).toInt()
                val relLe = ((z.left.loopEnd.toLong() + z.loopEndOff.toLong()) - extracted.start.toLong())
                    .coerceIn(0L, extracted.frames.toLong()).toInt()
                val baseSName = sanitizeFileName(z.left.name.ifBlank { rawName }, "sample").take(17)
                val rootAdj = (z.root - z.coarse - options.transpose).coerceIn(0, 127)

                if (extracted.channels == 2) {
                    val (lPcm, rPcm) = WavDecoder.deinterleavePcm16(extracted.pcm, 2)
                    val lIdx = samplesMeta.size
                    val rIdx = lIdx + 1
                    val sLIdx = appendPcm(
                        pcm = lPcm,
                        name = "${baseSName}L",
                        rate = extracted.rate,
                        root = rootAdj,
                        corr = z.fine,
                        ls = sampleCursor + relLs,
                        le = sampleCursor + relLe,
                        link = rIdx,
                        type = 2
                    )
                    val sRIdx = appendPcm(
                        pcm = rPcm ?: lPcm,
                        name = "${baseSName}R",
                        rate = extracted.rate,
                        root = rootAdj,
                        corr = z.fine,
                        ls = sampleCursor + relLs,
                        le = sampleCursor + relLe,
                        link = lIdx,
                        type = 4
                    )
                    izones.add(
                        BuiltInstZone(
                            sampleIdx = sLIdx,
                            zone = z,
                            sampleStart = samplesMeta[sLIdx].start,
                            sampleEnd = samplesMeta[sLIdx].end,
                            loopStart = samplesMeta[sLIdx].loopStart,
                            loopEnd = samplesMeta[sLIdx].loopEnd,
                            isStereoPairHalf = true,
                            panOverride = -500
                        )
                    )
                    izones.add(
                        BuiltInstZone(
                            sampleIdx = sRIdx,
                            zone = z,
                            sampleStart = samplesMeta[sRIdx].start,
                            sampleEnd = samplesMeta[sRIdx].end,
                            loopStart = samplesMeta[sRIdx].loopStart,
                            loopEnd = samplesMeta[sRIdx].loopEnd,
                            isStereoPairHalf = true,
                            panOverride = 500
                        )
                    )
                } else {
                    val sIdx = appendPcm(
                        pcm = extracted.pcm,
                        name = baseSName,
                        rate = extracted.rate,
                        root = rootAdj,
                        corr = z.fine,
                        ls = sampleCursor + relLs,
                        le = sampleCursor + relLe,
                        link = 0,
                        type = 1
                    )
                    izones.add(
                        BuiltInstZone(
                            sampleIdx = sIdx,
                            zone = z,
                            sampleStart = samplesMeta[sIdx].start,
                            sampleEnd = samplesMeta[sIdx].end,
                            loopStart = samplesMeta[sIdx].loopStart,
                            loopEnd = samplesMeta[sIdx].loopEnd,
                            isStereoPairHalf = false,
                            panOverride = null
                        )
                    )
                }
            }

            if (izones.isNotEmpty()) {
                val instIdx = instNames.size
                instNames.add(rawName.take(19))
                instZonesList.add(izones)
                builtPresets.add(BuiltPreset(rawName.take(19), bank, prog, instIdx))
            }
        }

        if (builtPresets.isEmpty()) {
            throw IllegalStateException("No hay zonas válidas para generar el archivo SF2")
        }

        // Helpers to write RIFF chunks
        fun ascii20(s: String): ByteArray {
            val out = ByteArray(20)
            val b = s.toByteArray(Charsets.ISO_8859_1)
            System.arraycopy(b, 0, out, 0, b.size.coerceAtMost(19))
            return out
        }

        fun chunk(id: String, data: ByteArray): ByteArray {
            val pad = data.size and 1
            val out = ByteArray(8 + data.size + pad)
            System.arraycopy(id.toByteArray(Charsets.ISO_8859_1), 0, out, 0, 4)
            ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).putInt(4, data.size)
            System.arraycopy(data, 0, out, 8, data.size)
            return out
        }

        fun concat(parts: List<ByteArray>): ByteArray {
            val bos = ByteArrayOutputStream()
            for (p in parts) bos.write(p)
            return bos.toByteArray()
        }

        fun list(type: String, data: ByteArray): ByteArray =
            chunk("LIST", concat(listOf(type.toByteArray(Charsets.ISO_8859_1), data)))

        fun genBytes(op: Int, amt: Int): ByteArray {
            val b = ByteArray(4)
            val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            bb.putShort(0, op.toShort())
            bb.putShort(2, (amt and 0xFFFF).toShort())
            return b
        }

        // phdr / pbag / pgen
        val phdrParts = ArrayList<ByteArray>(builtPresets.size + 1)
        val pbagParts = ArrayList<ByteArray>(builtPresets.size + 1)
        val pgenParts = ArrayList<ByteArray>(builtPresets.size)
        builtPresets.forEachIndexed { idx, p ->
            val h = ByteArray(38)
            System.arraycopy(ascii20(p.name), 0, h, 0, 20)
            val hb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
            hb.putShort(20, (p.program and 0xFFFF).toShort())
            hb.putShort(22, (p.bank and 0xFFFF).toShort())
            hb.putShort(24, (idx and 0xFFFF).toShort())
            phdrParts.add(h)

            val bg = ByteArray(4)
            ByteBuffer.wrap(bg).order(ByteOrder.LITTLE_ENDIAN).putShort(0, (idx and 0xFFFF).toShort())
            pbagParts.add(bg)
            pgenParts.add(genBytes(41, p.instIdx))
        }
        phdrParts.add(ByteArray(38).also {
            System.arraycopy(ascii20("EOP"), 0, it, 0, 20)
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putShort(24, (builtPresets.size and 0xFFFF).toShort())
        })
        pbagParts.add(ByteArray(4).also {
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putShort(0, (builtPresets.size and 0xFFFF).toShort())
        })

        // inst / ibag / igen
        val instParts = ArrayList<ByteArray>(instNames.size + 1)
        val ibagParts = ArrayList<ByteArray>()
        val igenParts = ArrayList<ByteArray>()
        var genCursor = 0
        var bagCursor = 0

        instNames.forEachIndexed { idx, iName ->
            val ih = ByteArray(22)
            System.arraycopy(ascii20(iName), 0, ih, 0, 20)
            ByteBuffer.wrap(ih).order(ByteOrder.LITTLE_ENDIAN).putShort(20, (bagCursor and 0xFFFF).toShort())
            instParts.add(ih)

            for (iz in instZonesList[idx]) {
                val bg = ByteArray(4)
                ByteBuffer.wrap(bg).order(ByteOrder.LITTLE_ENDIAN).putShort(0, (genCursor and 0xFFFF).toShort())
                ibagParts.add(bg)
                bagCursor++

                val z = iz.zone
                val g = ArrayList<ByteArray>(12)
                g.add(genBytes(43, (z.keyLow.coerceIn(0, 127)) or (z.keyHigh.coerceIn(0, 127) shl 8)))
                g.add(genBytes(44, (z.velLow.coerceIn(0, 127)) or (z.velHigh.coerceIn(0, 127) shl 8)))

                val rootAdj = (z.root - z.coarse - options.transpose).coerceIn(0, 127)
                g.add(genBytes(58, rootAdj))

                val panVal = iz.panOverride ?: (z.pan * 500f).roundToInt().coerceIn(-500, 500)
                if (panVal != 0) g.add(genBytes(17, panVal))

                val attenCb = ((z.attenDb - options.gainDb) * 10f).roundToInt().coerceIn(0, 1440)
                if (attenCb > 0) g.add(genBytes(48, attenCb))

                if (z.attack > 0f) {
                    val tc = (1200.0 * log10(z.attack.toDouble().coerceAtLeast(0.001)) / log10(2.0)).roundToInt().coerceIn(-12000, 8000)
                    g.add(genBytes(34, tc))
                }
                if (z.decay > 0f) {
                    val tc = (1200.0 * log10(z.decay.toDouble().coerceAtLeast(0.001)) / log10(2.0)).roundToInt().coerceIn(-12000, 8000)
                    g.add(genBytes(36, tc))
                }
                if (z.sustain >= 0f) {
                    val cb = (-200.0 * log10(z.sustain.toDouble().coerceIn(0.001, 1.0))).roundToInt().coerceIn(0, 1000)
                    g.add(genBytes(37, cb))
                }
                if (z.release > 0f) {
                    val tc = (1200.0 * log10(z.release.toDouble().coerceAtLeast(0.001)) / log10(2.0)).roundToInt().coerceIn(-12000, 8000)
                    g.add(genBytes(38, tc))
                }

                val hasLoop = (z.loopMode == 1 || z.loopMode == 3) && iz.loopEnd > iz.loopStart
                g.add(genBytes(54, if (hasLoop) z.loopMode else 0))
                // sampleID (op 53) MUST be the last generator in an instrument zone per SF2 spec
                g.add(genBytes(53, iz.sampleIdx))

                igenParts.addAll(g)
                genCursor += g.size
            }
        }
        instParts.add(ByteArray(22).also {
            System.arraycopy(ascii20("EOI"), 0, it, 0, 20)
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putShort(20, (bagCursor and 0xFFFF).toShort())
        })
        ibagParts.add(ByteArray(4).also {
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putShort(0, (genCursor and 0xFFFF).toShort())
        })
        igenParts.add(ByteArray(4))

        // shdr
        val shdrParts = ArrayList<ByteArray>(samplesMeta.size + 1)
        for (s in samplesMeta) {
            val sh = ByteArray(46)
            System.arraycopy(ascii20(s.name), 0, sh, 0, 20)
            val sb = ByteBuffer.wrap(sh).order(ByteOrder.LITTLE_ENDIAN)
            sb.putInt(20, s.start)
            sb.putInt(24, s.end)
            sb.putInt(28, s.loopStart)
            sb.putInt(32, s.loopEnd)
            sb.putInt(36, s.rate)
            sh[40] = s.root.toByte()
            sh[41] = s.corr.toByte()
            sb.putShort(42, (s.link and 0xFFFF).toShort())
            sb.putShort(44, (s.type and 0xFFFF).toShort())
            shdrParts.add(sh)
        }
        shdrParts.add(ByteArray(46).also { System.arraycopy(ascii20("EOS"), 0, it, 0, 20) })

        val ifil = ByteArray(4).also {
            val b = ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN)
            b.putShort(0, 2)
            b.putShort(2, 1)
        }
        val infoChunk = list(
            "INFO",
            concat(
                listOf(
                    chunk("ifil", ifil),
                    chunk("isng", "EMU8000\u0000".toByteArray(Charsets.ISO_8859_1)),
                    chunk("INAM", (bankName.take(64) + "\u0000").toByteArray(Charsets.ISO_8859_1)),
                    chunk("ISFT", "ClientDWP v1.0\u0000".toByteArray(Charsets.ISO_8859_1))
                )
            )
        )
        val sdtaChunk = list("sdta", chunk("smpl", smplOut.toByteArray()))
        val pdtaChunk = list(
            "pdta",
            concat(
                listOf(
                    chunk("phdr", concat(phdrParts)),
                    chunk("pbag", concat(pbagParts)),
                    chunk("pmod", ByteArray(10)),
                    chunk("pgen", concat(pgenParts)),
                    chunk("inst", concat(instParts)),
                    chunk("ibag", concat(ibagParts)),
                    chunk("imod", ByteArray(10)),
                    chunk("igen", concat(igenParts)),
                    chunk("shdr", concat(shdrParts))
                )
            )
        )

        val body = concat(listOf("sfbk".toByteArray(Charsets.ISO_8859_1), infoChunk, sdtaChunk, pdtaChunk))
        val riff = ByteArray(8 + body.size)
        System.arraycopy("RIFF".toByteArray(Charsets.ISO_8859_1), 0, riff, 0, 4)
        ByteBuffer.wrap(riff).order(ByteOrder.LITTLE_ENDIAN).putInt(4, body.size)
        System.arraycopy(body, 0, riff, 8, body.size)
        return riff
    }

    /** Convenience helper: exports a single instrument/preset as its own .sf2 bytes. */
    fun buildSingleSf2(
        name: String,
        bank: Int,
        program: Int,
        zones: List<Sf2Zone>,
        sourceSf: Sf2Data,
        options: ConversionOptions
    ): ByteArray = buildSf2Bytes(
        bankName = name,
        entries = listOf(Triple(name, bank to program, zones)),
        sourceSf = sourceSf,
        options = options
    )
}
