package com.example.engine

import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

object AudioProcessor {

    /**
     * Extracts raw PCM16 for preview or WAV/SFZ export using bulk block reads
     * (safe and fast even on disk-backed multi-GB SoundFonts).
     */
    fun extractZonePcm(
        z: Sf2Zone,
        sf: Sf2Data,
        trimSilence: Boolean = false,
        toMono: Boolean = false,
        reverse: Boolean = false,
        fadeMs: Int = 0,
        normalize: Boolean = false
    ): ProcessedPcm {
        val s = z.left
        var start = (s.start + z.startOff).coerceAtLeast(s.start)
        var end = (s.end + z.endOff).coerceAtMost(s.end).coerceAtLeast(start + 1)

        if (trimSilence && z.loopMode == 0 && end - start > 1) {
            val probe = ShortArray(4096)
            // Trim leading silence in blocks
            while (start < end - 1) {
                val n = (end - 1 - start).coerceAtMost(probe.size)
                val read = sf.readSamplesInt16(start, n, probe, 0)
                if (read <= 0) break
                var found = -1
                for (i in 0 until read) {
                    if (abs(probe[i].toInt()) >= 64) {
                        found = i
                        break
                    }
                }
                if (found >= 0) {
                    start += found
                    break
                }
                start += read
            }
            // Trim trailing silence in blocks
            while (end > start + 1) {
                val n = (end - start - 1).coerceAtMost(probe.size)
                val blockStart = end - n
                val read = sf.readSamplesInt16(blockStart, n, probe, 0)
                if (read <= 0) break
                var found = -1
                for (i in read - 1 downTo 0) {
                    if (abs(probe[i].toInt()) >= 64) {
                        found = i
                        break
                    }
                }
                if (found >= 0) {
                    end = blockStart + found + 1
                    break
                }
                end -= read
            }
        }

        val frames = (end - start).coerceAtLeast(1)
        val srcChannels = if (z.right != null) 2 else 1
        val outChannels = if (toMono && srcChannels == 2) 1 else srcChannels
        val pcm = ShortArray(frames * outChannels)

        val trimDelta = start - s.start
        val rightBase = (z.right?.start ?: 0) + trimDelta

        if (srcChannels == 1) {
            sf.readSamplesInt16(start, frames, pcm, 0)
        } else {
            // Read left and right channels in bulk to avoid per-sample seek/lock overhead
            val tmpL = ShortArray(frames)
            val tmpR = ShortArray(frames)
            sf.readSamplesInt16(start, frames, tmpL, 0)
            sf.readSamplesInt16(rightBase, frames, tmpR, 0)
            if (outChannels == 1) {
                for (i in 0 until frames) {
                    pcm[i] = ((tmpL[i].toInt() + tmpR[i].toInt()) / 2).toShort()
                }
            } else {
                var o = 0
                for (i in 0 until frames) {
                    pcm[o++] = tmpL[i]
                    pcm[o++] = tmpR[i]
                }
            }
        }

        if (reverse && z.loopMode == 0) {
            for (i in 0 until frames / 2) {
                val opp = frames - 1 - i
                for (ch in 0 until outChannels) {
                    val a = i * outChannels + ch
                    val b = opp * outChannels + ch
                    val tmp = pcm[a]
                    pcm[a] = pcm[b]
                    pcm[b] = tmp
                }
            }
        }

        val rate = if (s.rate > 0) s.rate else 44100
        if (fadeMs > 0) {
            val fn = minOf(frames, floor(rate.toDouble() * fadeMs / 1000.0).toInt())
            if (fn > 0) {
                for (i in 0 until fn) {
                    val g = i.toFloat() / fn
                    val tail = frames - 1 - i
                    for (ch in 0 until outChannels) {
                        val a = i * outChannels + ch
                        val b = tail * outChannels + ch
                        pcm[a] = (pcm[a] * g).roundToInt().coerceIn(-32768, 32767).toShort()
                        pcm[b] = (pcm[b] * g).roundToInt().coerceIn(-32768, 32767).toShort()
                    }
                }
            }
        }

        if (normalize) {
            var peak = 0
            for (sample in pcm) {
                val a = abs(sample.toInt())
                if (a > peak) peak = a
            }
            if (peak > 0) {
                val target = 10.0.pow(-0.3 / 20.0) * 32767.0
                val scale = target / peak.toDouble()
                for (i in pcm.indices) {
                    pcm[i] = (pcm[i] * scale).roundToInt().coerceIn(-32768, 32767).toShort()
                }
            }
        }

        return ProcessedPcm(pcm = pcm, channels = outChannels, rate = rate, start = start, frames = frames)
    }

    /** Writes a standard 16-bit PCM RIFF WAVE header + audio straight to [out] using a 64 KB buffer. */
    fun writeWavTo(out: OutputStream, pcm: ShortArray, channels: Int, rate: Int, scratchBuf: ByteArray = ByteArray(64 * 1024)) {
        val dataLen = pcm.size * 2
        val header = ByteArray(44)
        val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        fun wstr(offset: Int, s: String) {
            for (i in s.indices) header[offset + i] = s[i].code.toByte()
        }
        wstr(0, "RIFF")
        bb.putInt(4, 36 + dataLen)
        wstr(8, "WAVE")
        wstr(12, "fmt ")
        bb.putInt(16, 16)
        bb.putShort(20, 1) // PCM
        bb.putShort(22, channels.toShort())
        bb.putInt(24, rate)
        bb.putInt(28, rate * channels * 2)
        bb.putShort(32, (channels * 2).toShort())
        bb.putShort(34, 16)
        wstr(36, "data")
        bb.putInt(40, dataLen)
        out.write(header)

        var idx = 0
        val maxSamplesPerChunk = (scratchBuf.size / 2).coerceAtLeast(1)
        while (idx < pcm.size) {
            val n = (pcm.size - idx).coerceAtMost(maxSamplesPerChunk)
            var bi = 0
            for (i in 0 until n) {
                val s = pcm[idx + i].toInt()
                scratchBuf[bi++] = (s and 0xFF).toByte()
                scratchBuf[bi++] = ((s shr 8) and 0xFF).toByte()
            }
            out.write(scratchBuf, 0, bi)
            idx += n
        }
    }

    /** Encodes interleaved 16-bit signed PCM into a standard RIFF WAVE byte array. */
    fun wavBytes(pcm: ShortArray, channels: Int, rate: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(44 + pcm.size * 2)
        writeWavTo(out, pcm, channels, rate)
        return out.toByteArray()
    }
}
