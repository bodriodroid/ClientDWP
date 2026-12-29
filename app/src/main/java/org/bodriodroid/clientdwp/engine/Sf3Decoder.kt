package org.bodriodroid.clientdwp.engine

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException

/**
 * Decodes MuseScore SoundFont 3 (.sf3) files whose `shdr` samples carry the Vorbis flag
 * (`type & 0x10 != 0` and byte offsets into `smpl`) into a clean disk-backed [Sf2Data]
 * with uncompressed PCM16 samples.
 *
 * Uses Android's native `MediaExtractor` + `MediaCodec` (`audio/vorbis`) with zero external deps.
 */
object Sf3Decoder {

    private const val VORBIS_FLAG = 0x10

    data class DecodedOgg(
        val pcm: ShortArray,
        val sampleRate: Int,
        val channels: Int
    )

    /** Optional hook used in JVM unit tests where Android MediaCodec is unavailable. */
    @Volatile
    var testOggDecoder: ((oggBytes: ByteArray, rateHint: Int) -> DecodedOgg?)? = null

    fun isSf3(sf: Sf2Data): Boolean =
        sf.samples.any { (it.type and VORBIS_FLAG) != 0 }

    fun hasVorbisMagic(file: File): Boolean {
        val sf = try {
            Sf2Parser.parseFile(file, file.name)
        } catch (_: Exception) {
            return false
        }
        return sf.use { isSf3(it) }
    }

    /**
     * Converts an SF3 file directly on disk into a PCM16 disk-backed [Sf2Data] backed by [outPcmFile].
     * Preserves all presets, bags, generators, instruments, loops, and stereo sample links.
     */
    fun decodeSf3File(
        sf3File: File,
        displayName: String,
        tempDir: File,
        isCancelled: () -> Boolean = { false },
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): Sf2Data {
        val parsed = Sf2Parser.parseFile(sf3File, displayName)
        if (!isSf3(parsed)) {
            return parsed
        }
        val decodedPcmFile = File(tempDir, "sf3_decoded_${System.currentTimeMillis()}.pcm")
        val tmpOgg = File(tempDir, "sf3_sample_tmp.ogg")
        val newSamples = ArrayList<Sf2Sample>(parsed.samples.size)
        var sampleCursor = 0L

        try {
            RandomAccessFile(sf3File, "r").use { raf ->
                BufferedOutputStream(FileOutputStream(decodedPcmFile), 64 * 1024).use { pcmOut ->
                    val total = parsed.samples.size
                    val copyBuf = ByteArray(64 * 1024)
                    val pcmWriteBuf = ByteArray(64 * 1024)

                    fun writeShorts(shorts: ShortArray) {
                        var idx = 0
                        val maxShorts = pcmWriteBuf.size / 2
                        while (idx < shorts.size) {
                            val n = (shorts.size - idx).coerceAtMost(maxShorts)
                            var bi = 0
                            for (i in 0 until n) {
                                val v = shorts[idx + i].toInt()
                                pcmWriteBuf[bi++] = (v and 0xFF).toByte()
                                pcmWriteBuf[bi++] = ((v shr 8) and 0xFF).toByte()
                            }
                            pcmOut.write(pcmWriteBuf, 0, bi)
                            idx += n
                        }
                    }

                    val padBytes = ByteArray(46 * 2)

                    parsed.samples.forEachIndexed { idx, s ->
                        if (isCancelled()) throw CancellationException("SF3 decode cancelled")
                        if (s.name.equals("EOS", ignoreCase = true) || idx == parsed.samples.lastIndex && s.end <= s.start) {
                            newSamples.add(s.copy(start = sampleCursor.toInt(), end = sampleCursor.toInt(), type = 0))
                            return@forEachIndexed
                        }

                        val isOgg = (s.type and VORBIS_FLAG) != 0
                        if (isOgg) {
                            val byteStart = parsed.smplOffset + (s.start.toLong() and 0xFFFF_FFFFL)
                            val byteEnd = parsed.smplOffset + (s.end.toLong() and 0xFFFF_FFFFL)
                            val byteLen = (byteEnd - byteStart).coerceAtLeast(0L)
                            if (byteLen <= 0L || byteStart >= sf3File.length()) {
                                newSamples.add(s.copy(start = sampleCursor.toInt(), end = sampleCursor.toInt(), type = s.type and VORBIS_FLAG.inv()))
                                return@forEachIndexed
                            }

                            val oggBytes = ByteArray(byteLen.coerceAtMost(32L * 1024L * 1024L).toInt())
                            raf.seek(byteStart)
                            raf.readFully(oggBytes)

                            val decoded = testOggDecoder?.invoke(oggBytes, s.rate)
                                ?: decodeOggWithMediaCodec(oggBytes, tmpOgg, s.rate)

                            val monoOrLeft = if (decoded.channels > 1) {
                                WavDecoder.deinterleavePcm16(decoded.pcm, decoded.channels).first
                            } else decoded.pcm

                            val startIdx = sampleCursor.toInt()
                            writeShorts(monoOrLeft)
                            pcmOut.write(padBytes)
                            val endIdx = startIdx + monoOrLeft.size
                            sampleCursor += monoOrLeft.size + 46

                            // In SF3, loopStart/loopEnd are relative to sample start (0)
                            val rawLs = s.loopStart.toLong() and 0xFFFF_FFFFL
                            val rawLe = s.loopEnd.toLong() and 0xFFFF_FFFFL
                            val absLs = (startIdx + rawLs.coerceIn(0L, monoOrLeft.size.toLong())).toInt()
                            val absLe = (startIdx + rawLe.coerceIn(0L, monoOrLeft.size.toLong())).toInt()

                            newSamples.add(
                                s.copy(
                                    start = startIdx,
                                    end = endIdx,
                                    loopStart = absLs,
                                    loopEnd = if (absLe > absLs) absLe else absLs,
                                    rate = if (decoded.sampleRate > 0) decoded.sampleRate else s.rate,
                                    type = s.type and VORBIS_FLAG.inv()
                                )
                            )
                        } else {
                            // Uncompressed PCM16 sample inside SF3
                            val sStart = s.start.toLong() and 0xFFFF_FFFFL
                            val sEnd = s.end.toLong() and 0xFFFF_FFFFL
                            val frames = (sEnd - sStart).coerceAtLeast(0L)
                            val startIdx = sampleCursor.toInt()
                            var remainingBytes = frames * 2L
                            raf.seek(parsed.smplOffset + sStart * 2L)
                            while (remainingBytes > 0L) {
                                val chunk = remainingBytes.coerceAtMost(copyBuf.size.toLong()).toInt()
                                val r = raf.read(copyBuf, 0, chunk)
                                if (r <= 0) break
                                pcmOut.write(copyBuf, 0, r)
                                remainingBytes -= r
                            }
                            pcmOut.write(padBytes)
                            val endIdx = (startIdx + frames).toInt()
                            sampleCursor += frames + 46
                            val relLs = (s.loopStart.toLong() - sStart).coerceIn(0L, frames)
                            val relLe = (s.loopEnd.toLong() - sStart).coerceIn(0L, frames)
                            newSamples.add(
                                s.copy(
                                    start = startIdx,
                                    end = endIdx,
                                    loopStart = (startIdx + relLs).toInt(),
                                    loopEnd = (startIdx + relLe).toInt()
                                )
                            )
                        }

                        if (idx % 8 == 0 || idx == total - 1) {
                            onProgress(idx + 1, total)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            decodedPcmFile.delete()
            parsed.close()
            throw e
        } finally {
            tmpOgg.delete()
        }

        parsed.close()
        return Sf2Data(
            source = FileSampleSource(decodedPcmFile),
            fileName = displayName,
            smplOffset = 0L,
            smplSize = decodedPcmFile.length(),
            presets = parsed.presets,
            pbags = parsed.pbags,
            pgens = parsed.pgens,
            instruments = parsed.instruments,
            ibags = parsed.ibags,
            igens = parsed.igens,
            samples = newSamples
        )
    }

    private fun decodeOggWithMediaCodec(oggBytes: ByteArray, tmpOgg: File, rateHint: Int): DecodedOgg {
        FileOutputStream(tmpOgg).use { it.write(oggBytes) }
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(tmpOgg.absolutePath)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    format = f
                    break
                }
            }
            if (trackIndex < 0 || format == null) {
                throw IllegalStateException("No se encontró pista Ogg Vorbis en el sample SF3")
            }
            extractor.selectTrack(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: "audio/vorbis"
            val sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else rateHint.coerceAtLeast(1000)
            var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else 1

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val info = MediaCodec.BufferInfo()
            val outBytes = ByteArrayOutputStream(oggBytes.size * 4)
            var inputDone = false
            var outputDone = false
            var outRate = sampleRate

            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val size = extractor.readSampleData(inBuf, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val chunk = ByteArray(info.size)
                            outBuf.get(chunk)
                            outBytes.write(chunk)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val of = codec.outputFormat
                        if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            outRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER && inputDone -> {
                        // Safety exit if codec stalls after EOS
                        outputDone = true
                    }
                }
            }

            val raw = outBytes.toByteArray()
            val shorts = ShortArray(raw.size / 2)
            ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
            DecodedOgg(shorts, outRate, channels.coerceAtLeast(1))
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
        }
    }
}
