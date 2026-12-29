package org.bodriodroid.clientdwp.engine

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

object DwpWriter {

    private data class RawChunk(val tag: Int, val payload: ByteArray)

    private fun writeChunkHeader(out: OutputStream, tag: Int, size: Int, hdr: ByteArray) {
        hdr[0] = (tag and 0xFF).toByte()
        hdr[1] = ((tag shr 8) and 0xFF).toByte()
        hdr[2] = ((tag shr 16) and 0xFF).toByte()
        hdr[3] = ((tag shr 24) and 0xFF).toByte()
        hdr[4] = (size and 0xFF).toByte()
        hdr[5] = ((size shr 8) and 0xFF).toByte()
        hdr[6] = ((size shr 16) and 0xFF).toByte()
        hdr[7] = ((size shr 24) and 0xFF).toByte()
        hdr[8] = 0; hdr[9] = 0; hdr[10] = 0; hdr[11] = 0
        out.write(hdr, 0, 12)
    }

    private fun writeChunk(out: OutputStream, tag: Int, payload: ByteArray, hdr: ByteArray = ByteArray(12)) {
        writeChunkHeader(out, tag, payload.size, hdr)
        if (payload.isNotEmpty()) out.write(payload)
    }

    private fun chunkBytes(tag: Int, payload: ByteArray): ByteArray {
        val out = ByteArray(12 + payload.size)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(0, tag)
        bb.putInt(4, payload.size)
        System.arraycopy(payload, 0, out, 12, payload.size)
        return out
    }

    private fun textPayload(s: String): ByteArray =
        s.toByteArray(Charsets.ISO_8859_1)

    private fun parseChunks(data: ByteArray, start: Int = 0, end: Int = data.size, stopAtTerm: Boolean = false): List<RawChunk> {
        val out = ArrayList<RawChunk>()
        val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        var o = start
        while (o + 12 <= end && o + 12 <= data.size) {
            val tag = bb.getInt(o)
            val len = bb.getInt(o + 4)
            if (len < 0 || o + 12 + len > data.size) break
            val payload = data.copyOfRange(o + 12, o + 12 + len)
            out.add(RawChunk(tag, payload))
            o += 12 + len
            if (stopAtTerm && (tag == 2 || tag == 4)) break
        }
        return out
    }

    private val templateContainerChunks: List<RawChunk> by lazy {
        parseChunks(DwpTemplates.containerBytes)
    }

    /**
     * Streams a monolithic DirectWave .dwp straight to [dest], using [scratchFile]
     * so only one zone's audio is ever allocated in RAM (ideal for multi-GB SF2s).
     */
    fun writeDwpTo(
        dest: OutputStream,
        name: String,
        zones: List<Sf2Zone>,
        sf: Sf2Data,
        options: ConversionOptions,
        scratchFile: File? = null,
        isCancelled: () -> Boolean = { false }
    ) {
        if (scratchFile != null) {
            var totalSize = 0L
            try {
                BufferedOutputStream(FileOutputStream(scratchFile), 64 * 1024).use { bos ->
                    totalSize = writeDwpBodyStream(bos, name, zones, sf, options, isCancelled)
                }
                // Patch monolithic DwPr size (0x28) and zone count (0x4a) directly on disk
                RandomAccessFile(scratchFile, "rw").use { raf ->
                    val sz = (totalSize - 48L).coerceAtLeast(0L).toInt()
                    raf.seek(0x28L)
                    raf.write(sz and 0xFF)
                    raf.write((sz shr 8) and 0xFF)
                    raf.write((sz shr 16) and 0xFF)
                    raf.write((sz shr 24) and 0xFF)
                    val zc = zones.size
                    raf.seek(0x4aL)
                    raf.write(zc and 0xFF)
                    raf.write((zc shr 8) and 0xFF)
                    raf.write((zc shr 16) and 0xFF)
                    raf.write((zc shr 24) and 0xFF)
                }
                val copyBuf = ByteArray(64 * 1024)
                FileInputStream(scratchFile).use { fis ->
                    while (true) {
                        if (isCancelled()) throw java.util.concurrent.CancellationException("Export cancelled")
                        val r = fis.read(copyBuf)
                        if (r < 0) break
                        dest.write(copyBuf, 0, r)
                    }
                }
            } finally {
                if (scratchFile.exists()) scratchFile.delete()
            }
        } else {
            val data = makeDwp(name, zones, sf, options, isCancelled)
            dest.write(data)
        }
    }

    private fun writeDwpBodyStream(
        out: OutputStream,
        name: String,
        zones: List<Sf2Zone>,
        sf: Sf2Data,
        options: ConversionOptions,
        isCancelled: () -> Boolean
    ): Long {
        val hdr = ByteArray(12)
        val scratchBytes = ByteArray(64 * 1024)
        val pre = DwpTemplates.preambleBytes
        out.write(pre)
        var bytesWritten = pre.size.toLong()

        fun wChunk(tag: Int, payload: ByteArray) {
            writeChunk(out, tag, payload, hdr)
            bytesWritten += 12L + payload.size
        }

        wChunk(0x66, textPayload(name))
        wChunk(0x67, textPayload("D:\\${sanitizeFileName(name)}.dwp"))
        wChunk(0x68, ByteArray(10))
        wChunk(0x69, DwpTemplates.program1Bytes)
        wChunk(0x6a, DwpTemplates.program2Bytes)
        wChunk(0x6b, DwpTemplates.program3Bytes)
        wChunk(0x6c, DwpTemplates.program4Bytes)
        wChunk(0x6c, DwpTemplates.program4Bytes)
        val empty4 = ByteArray(4)
        repeat(4) { wChunk(0x6d, empty4) }
        val slot = ByteArray(13)
        val slotBb = ByteBuffer.wrap(slot).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 100) {
            slotBb.putInt(0, i)
            slotBb.putFloat(5, 1.0f)
            wChunk(0x6e, slot)
        }

        val zoneCounter = ByteArray(12)
        for (i in zones.indices) {
            if (isCancelled()) throw java.util.concurrent.CancellationException("Export cancelled")
            // Stream each zone container into a single-zone buffer or compute exact length first
            val containerBytes = makeContainer(name, zones[i], i, sf, options, scratchBytes)
            writeChunk(out, 0x0003, containerBytes, zoneCounter)
            bytesWritten += 12L + containerBytes.size
        }
        wChunk(0x0002, ByteArray(0))
        return bytesWritten
    }

    fun makeDwp(
        name: String,
        zones: List<Sf2Zone>,
        sf: Sf2Data,
        options: ConversionOptions,
        isCancelled: () -> Boolean = { false }
    ): ByteArray {
        val body = ByteArrayOutputStream(zones.size * 32_768 + 4096)
        val hdr = ByteArray(12)
        val scratchBytes = ByteArray(64 * 1024)
        writeChunk(body, 0x66, textPayload(name), hdr)
        writeChunk(body, 0x67, textPayload("D:\\${sanitizeFileName(name)}.dwp"), hdr)
        writeChunk(body, 0x68, ByteArray(10), hdr)
        writeChunk(body, 0x69, DwpTemplates.program1Bytes, hdr)
        writeChunk(body, 0x6a, DwpTemplates.program2Bytes, hdr)
        writeChunk(body, 0x6b, DwpTemplates.program3Bytes, hdr)
        writeChunk(body, 0x6c, DwpTemplates.program4Bytes, hdr)
        writeChunk(body, 0x6c, DwpTemplates.program4Bytes, hdr)
        val empty4 = ByteArray(4)
        repeat(4) { writeChunk(body, 0x6d, empty4, hdr) }
        val slot = ByteArray(13)
        val slotBb = ByteBuffer.wrap(slot).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 100) {
            slotBb.putInt(0, i)
            slotBb.putFloat(5, 1.0f)
            writeChunk(body, 0x6e, slot, hdr)
        }
        for (i in zones.indices) {
            if (isCancelled()) throw java.util.concurrent.CancellationException("Export cancelled")
            writeChunk(body, 0x0003, makeContainer(name, zones[i], i, sf, options, scratchBytes), hdr)
        }
        writeChunk(body, 0x0002, ByteArray(0), hdr)

        val pre = DwpTemplates.preambleBytes.copyOf()
        val bodyBytes = body.toByteArray()
        val content = ByteArray(pre.size + bodyBytes.size)
        System.arraycopy(pre, 0, content, 0, pre.size)
        System.arraycopy(bodyBytes, 0, content, pre.size, bodyBytes.size)

        val bb = ByteBuffer.wrap(content).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(0x28, content.size - 48)
        bb.putInt(0x4a, zones.size)
        return content
    }

    private fun makeContainer(
        instName: String,
        z: Sf2Zone,
        idx: Int,
        sf: Sf2Data,
        options: ConversionOptions,
        floatChunkBuf: ByteArray = ByteArray(64 * 1024)
    ): ByteArray {
        val s = z.left
        val (start, end) = AudioProcessor.computeZoneBounds(z, sf, options.trimSilence)

        val frames0 = (end - start).coerceAtLeast(1)
        val block = 512
        val frames = ceil(frames0.toDouble() / block).toInt() * block
        val srcChannels = if (z.right != null) 2 else 1
        val channels = if (options.toMono && srcChannels == 2) 1 else srcChannels
        val pcm = ShortArray((frames + block) * channels)

        // Bulk PCM read (1 seek per channel instead of per-sample locking!)
        val rightSample = z.right
        if (srcChannels == 1 || rightSample == null) {
            sf.readSamplesInt16(start, frames0, pcm, 256)
        } else {
            val tmpL = ShortArray(frames0)
            val tmpR = ShortArray(frames0)
            val rightBase = rightSample.start + (start - s.start)
            sf.readSamplesInt16(start, frames0, tmpL, 0)
            val rCount = (rightSample.end - rightBase).coerceIn(0, frames0)
            if (rCount > 0) {
                sf.readSamplesInt16(rightBase, rCount, tmpR, 0)
            }
            if (channels == 1) {
                // True 1-channel mono output cuts DWP size & RAM in half
                for (i in 0 until frames0) {
                    pcm[256 + i] = ((tmpL[i].toInt() + tmpR[i].toInt()) / 2).toShort()
                }
            } else {
                var o = 256 * 2
                for (i in 0 until frames0) {
                    pcm[o++] = tmpL[i]
                    pcm[o++] = tmpR[i]
                }
            }
        }

        if (options.reverse && z.loopMode == 0) {
            for (i in 0 until frames0 / 2) {
                val opp = frames0 - 1 - i
                for (ch in 0 until channels) {
                    val a = (256 + i) * channels + ch
                    val b = (256 + opp) * channels + ch
                    val t = pcm[a]
                    pcm[a] = pcm[b]
                    pcm[b] = t
                }
            }
        }

        val rate = if (s.rate > 0) s.rate else 44100
        if (options.fadeMs > 0) {
            val fn = minOf(frames0, floor(rate.toDouble() * options.fadeMs / 1000.0).toInt())
            if (fn > 0) {
                for (i in 0 until fn) {
                    val g = i.toFloat() / fn
                    val opp = frames0 - 1 - i
                    for (ch in 0 until channels) {
                        val a = (256 + i) * channels + ch
                        val b = (256 + opp) * channels + ch
                        pcm[a] = (pcm[a] * g).roundToInt().coerceIn(-32768, 32767).toShort()
                        pcm[b] = (pcm[b] * g).roundToInt().coerceIn(-32768, 32767).toShort()
                    }
                }
            }
        }

        // Fold fine-tune outside -50..50 cents into semitone root shift (lossless tuning)
        val extraSemi = (z.fine / 100.0).roundToInt()
        val remFine = (z.fine - extraSemi * 100).coerceIn(-50, 50)
        val rootAdj = (z.root - z.coarse - extraSemi - options.transpose).coerceIn(0, 127)
        val safeInst = sanitizeFileName(instName)
        val suffix = if (idx > 0) "_$idx" else ""
        val sampleName = "${safeInst}_${MidiTables.noteName(rootAdj)}_${z.velHigh}$suffix"

        val hdr = ByteArray(12)
        val out = ByteArrayOutputStream(pcm.size * 4 + 2048)
        for (c in templateContainerChunks) {
            val p = c.payload.copyOf()
            val dv = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
            when (c.tag) {
                0x01f4 -> {
                    p[0] = rootAdj.toByte()
                    p[1] = z.keyLow.coerceIn(0, 127).toByte()
                    p[2] = z.keyHigh.coerceIn(0, 127).toByte()
                    p[3] = (if (z.velLow <= 1) 0 else z.velLow).coerceIn(0, 127).toByte()
                    p[4] = z.velHigh.coerceIn(0, 127).toByte()
                    val gainLin = 10.0.pow((-z.attenDb + options.gainDb) / 20.0).toFloat().coerceIn(0f, 1f)
                    dv.putFloat(9, gainLin)
                    dv.putFloat(13, (z.pan / 2f + 0.5f).coerceIn(0f, 1f))
                    writeChunk(out, c.tag, p, hdr)
                }
                0x01f5 -> writeChunk(out, c.tag, textPayload(sampleName), hdr)
                0x01f6 -> writeChunk(out, c.tag, textPayload("D:\\$safeInst\\$sampleName.wav"), hdr)
                0x01f7 -> {
                    dv.putInt(0, frames)
                    dv.putInt(8, channels)
                    var stride = 4
                    val targetStride = ceil(frames.toDouble() / 8192.0).toInt()
                    while (stride < targetStride) stride *= 2
                    dv.putInt(12, stride)
                    dv.putFloat(16, rate.toFloat())
                    val ls = ((s.loopStart.toLong() + z.loopStartOff.toLong()) - start.toLong())
                        .coerceIn(0L, frames.toLong()).toInt()
                    val le = ((s.loopEnd.toLong() + z.loopEndOff.toLong()) - start.toLong())
                        .coerceIn(0L, frames.toLong()).toInt()
                    if ((z.loopMode == 1 || z.loopMode == 3) && le > ls) {
                        dv.putInt(20, if (z.loopMode == 3) 3 else 2)
                        dv.putInt(24, ls)
                        dv.putInt(28, le)
                    } else {
                        dv.putInt(20, 0)
                        dv.putInt(24, 0)
                        dv.putInt(28, 0)
                    }
                    writeChunk(out, c.tag, p, hdr)
                }
                0x01f8 -> {
                    p[5] = remFine.toByte()
                    writeChunk(out, c.tag, p, hdr)
                }
                0x01fd -> {
                    fun knob(v: Float): Float? = if (v < 0f) null else (v / 9.07f).toDouble().pow(1.0 / 3.0).toFloat().coerceIn(0f, 1f)
                    knob(z.attack)?.let { dv.putFloat(0, it) }
                    knob(z.decay)?.let { dv.putFloat(4, it) }
                    if (z.sustain >= 0f) dv.putFloat(8, z.sustain.coerceIn(0f, 1f))
                    knob(z.release)?.let { dv.putFloat(12, it) }
                    writeChunk(out, c.tag, p, hdr)
                }
                0x0004 -> {
                    var scale = 1f / 32768f
                    if (options.normalize) {
                        var peak = 0
                        for (sample in pcm) {
                            val a = abs(sample.toInt())
                            if (a > peak) peak = a
                        }
                        if (peak > 0) {
                            scale = ((10.0.pow(-0.3 / 20.0) * 32767.0 / peak.toDouble()) / 32768.0).toFloat()
                        }
                    }
                    // Stream float32 samples in reusable 64 KB chunks via raw int bits (zero giant ByteArray!)
                    writeChunkHeader(out, 0x0205, pcm.size * 4, hdr)
                    val floatsPerChunk = (floatChunkBuf.size / 4).coerceAtLeast(1)
                    var pos = 0
                    while (pos < pcm.size) {
                        val n = (pcm.size - pos).coerceAtMost(floatsPerChunk)
                        var bi = 0
                        for (j in 0 until n) {
                            val bits = java.lang.Float.floatToRawIntBits(pcm[pos + j] * scale)
                            floatChunkBuf[bi++] = (bits and 0xFF).toByte()
                            floatChunkBuf[bi++] = ((bits shr 8) and 0xFF).toByte()
                            floatChunkBuf[bi++] = ((bits shr 16) and 0xFF).toByte()
                            floatChunkBuf[bi++] = ((bits shr 24) and 0xFF).toByte()
                        }
                        out.write(floatChunkBuf, 0, bi)
                        pos += n
                    }
                    writeChunk(out, c.tag, p, hdr)
                }
                else -> writeChunk(out, c.tag, p, hdr)
            }
        }
        return out.toByteArray()
    }

    /** Generates a DirectWave 16-channel bank (.dwb). */
    fun makeDwb(
        entries: List<Pair<String, List<Sf2Zone>>>,
        sf: Sf2Data,
        options: ConversionOptions,
        isCancelled: () -> Boolean = { false }
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(DwpTemplates.bankHeaderBytes)
        out.write(chunkBytes(0x0206, DwpTemplates.bankSettingsBytes))
        for (ch in 0 until 16) {
            val block = DwpTemplates.bankChannelBytes.copyOf()
            val bb = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN)
            bb.putInt(0, ch)
            bb.putInt(520, ch)
            writeChunk(out, 0x0005, block)
        }
        for (slot in 0 until 16) {
            if (isCancelled()) throw java.util.concurrent.CancellationException("Export cancelled")
            val entry = entries.getOrNull(slot)
            val dwp = if (entry != null) {
                makeDwp(entry.first, entry.second, sf, options, isCancelled)
            } else {
                makeDwp("Empty", emptyList(), sf, options, isCancelled)
            }
            val payload = dwp.copyOfRange(48, dwp.size)
            ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).putInt(0x0c, slot)
            writeChunk(out, 0x0001, payload)
        }
        return out.toByteArray()
    }

    /** Builds SFZ definition text referencing samples inside `samples/`. Always formats floats with Locale.US dots. */
    fun makeSfzText(
        name: String,
        zones: List<Sf2Zone>,
        sf: Sf2Data,
        options: ConversionOptions,
        sampleFileNames: List<String>
    ): ByteArray {
        val sb = StringBuilder()
        sb.append("// ").append(name).append(" — generado con ClientDWP\n")
        sb.append("<control>\ndefault_path=samples/\n\n<group>\n")
        zones.forEachIndexed { i, z ->
            val fn = sampleFileNames.getOrElse(i) { "${sanitizeFileName(name)}_$i.wav" }
            val (start, end) = AudioProcessor.computeZoneBounds(z, sf, options.trimSilence)
            val frames = (end - start).coerceAtLeast(1)
            val rootAdj = (z.root - z.coarse - options.transpose).coerceIn(0, 127)
            val volDb = -z.attenDb + options.gainDb
            sb.append("\n<region>\n")
            sb.append("sample=").append(fn).append('\n')
            sb.append("lokey=").append(z.keyLow).append(" hikey=").append(z.keyHigh)
                .append(" pitch_keycenter=").append(rootAdj).append('\n')
            sb.append("lovel=").append(z.velLow).append(" hivel=").append(z.velHigh).append('\n')
            if (abs(volDb) > 0.01f) sb.append("volume=").append(String.format(Locale.US, "%.1f", volDb)).append('\n')
            if (abs(z.pan) > 0.001f) sb.append("pan=").append((z.pan * 100f).roundToInt()).append('\n')
            if (z.fine != 0) sb.append("tune=").append(z.fine).append('\n')
            if (z.loopMode == 1 || z.loopMode == 3) {
                val ls = ((z.left.loopStart.toLong() + z.loopStartOff.toLong()) - start.toLong())
                    .coerceIn(0L, frames.toLong()).toInt()
                val le = ((z.left.loopEnd.toLong() + z.loopEndOff.toLong()) - start.toLong())
                    .coerceIn(0L, frames.toLong()).toInt()
                if (le > ls) {
                    sb.append("loop_mode=").append(if (z.loopMode == 3) "loop_sustain" else "loop_continuous").append('\n')
                    sb.append("loop_start=").append(ls).append('\n')
                    sb.append("loop_end=").append(le).append('\n')
                }
            }
            if (z.attack >= 0f) sb.append("ampeg_attack=").append(String.format(Locale.US, "%.3f", z.attack)).append('\n')
            if (z.decay >= 0f) sb.append("ampeg_decay=").append(String.format(Locale.US, "%.3f", z.decay)).append('\n')
            if (z.sustain >= 0f) sb.append("ampeg_sustain=").append((z.sustain * 100f).roundToInt().coerceIn(0, 100)).append('\n')
            if (z.release >= 0f) sb.append("ampeg_release=").append(String.format(Locale.US, "%.3f", z.release)).append('\n')
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    /** Parses an existing DirectWave .dwp file for inspection, WAV extraction, or SFZ conversion. */
    fun inspectDwp(data: ByteArray, fileName: String): DwpInspectionResult {
        if (data.size < 0x5a) {
            throw IllegalArgumentException("Archivo DWP demasiado pequeño")
        }
        val magic = String(data, 0, 4, Charsets.ISO_8859_1)
        if (magic != "DwPr") {
            throw IllegalArgumentException("$fileName no es un archivo DWP válido (falta cabecera DwPr)")
        }
        val dv = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val headerCount = dv.getInt(0x4a)
        var instName = fileName.replace(Regex("""\.dwp$""", RegexOption.IGNORE_CASE), "")
        val zones = ArrayList<DwpZone>()

        for (c in parseChunks(data, start = 0x5a, end = data.size, stopAtTerm = true)) {
            if (c.tag == 0x66) {
                instName = String(c.payload, Charsets.ISO_8859_1).trim()
            }
            if (c.tag != 3) continue
            var zName = ""
            var root = 60
            var keyLow = 0
            var keyHigh = 127
            var velLow = 0
            var velHigh = 127
            var frames = 0
            var channels = 1
            var rate = 44100f
            var loopMode = 0
            var loopStart = 0
            var loopEnd = 0
            var pcm: ShortArray? = null

            for (ic in parseChunks(c.payload, start = 0, end = c.payload.size, stopAtTerm = true)) {
                val pdv = ByteBuffer.wrap(ic.payload).order(ByteOrder.LITTLE_ENDIAN)
                when (ic.tag) {
                    0x1f4 -> if (ic.payload.size >= 5) {
                        root = ic.payload[0].toInt() and 0xFF
                        keyLow = ic.payload[1].toInt() and 0xFF
                        keyHigh = ic.payload[2].toInt() and 0xFF
                        velLow = ic.payload[3].toInt() and 0xFF
                        velHigh = ic.payload[4].toInt() and 0xFF
                    }
                    0x1f5 -> zName = String(ic.payload, Charsets.ISO_8859_1).trim()
                    0x1f7 -> if (ic.payload.size >= 32) {
                        frames = pdv.getInt(0)
                        channels = pdv.getInt(8).coerceAtLeast(1)
                        rate = pdv.getFloat(16).let { if (it <= 0f) 44100f else it }
                        loopMode = pdv.getInt(20)
                        loopStart = pdv.getInt(24)
                        loopEnd = pdv.getInt(28)
                    }
                    0x205 -> {
                        val total = ic.payload.size / 4
                        val guard = 256 * channels
                        val usable = (total - guard * 2).coerceAtLeast(0)
                        val arr = ShortArray(usable)
                        for (i in 0 until usable) {
                            val raw = pdv.getFloat((guard + i) * 4)
                            val v = if (raw.isFinite()) raw else 0f
                            arr[i] = (v * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                        }
                        pcm = arr
                    }
                }
            }
            zones.add(
                DwpZone(
                    name = zName.ifBlank { "zona_${zones.size}" },
                    root = root,
                    keyLow = keyLow,
                    keyHigh = keyHigh,
                    velLow = velLow,
                    velHigh = velHigh,
                    frames = frames,
                    channels = channels,
                    rate = rate,
                    loopMode = loopMode,
                    loopStart = loopStart,
                    loopEnd = loopEnd,
                    pcm = pcm
                )
            )
        }

        return DwpInspectionResult(
            fileName = fileName,
            instrumentName = instName,
            headerCount = headerCount,
            zones = zones
        )
    }
}
