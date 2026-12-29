package org.bodriodroid.clientdwp.engine

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Zero-dependency WAV decoder supporting PCM 8/16/24/32-bit and IEEE float32 (mono & stereo),
 * plus RIFF `smpl` chunk metadata (root key and loop start/end).
 */
object WavDecoder {

    data class DecodedWav(
        val left: ShortArray,
        val right: ShortArray?,
        val sampleRate: Int,
        val unityNote: Int? = null,
        val loopStart: Int = -1,
        val loopEnd: Int = -1
    ) {
        val frames: Int get() = left.size
        val channels: Int get() = if (right != null) 2 else 1
    }

    fun decode(input: InputStream): DecodedWav {
        val bos = ByteArrayOutputStream()
        val buf = ByteArray(32 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            bos.write(buf, 0, n)
        }
        return decode(bos.toByteArray())
    }

    fun decode(bytes: ByteArray): DecodedWav {
        if (bytes.size < 44) throw IllegalArgumentException("WAV demasiado pequeño")
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun id(pos: Int): String = String(bytes, pos, 4, Charsets.ISO_8859_1)
        if (id(0) != "RIFF" || id(8) != "WAVE") {
            throw IllegalArgumentException("Archivo WAV inválido (falta cabecera RIFF/WAVE)")
        }

        var audioFormat = 0
        var channels = 1
        var sampleRate = 44100
        var bitsPerSample = 16
        var dataStart = -1
        var dataSize = 0
        var unityNote: Int? = null
        var loopStart = -1
        var loopEnd = -1

        var o = 12
        while (o + 8 <= bytes.size) {
            val cid = id(o)
            val cSizeL = bb.getInt(o + 4).toLong() and 0xFFFF_FFFFL
            val maxAvail = (bytes.size - (o + 8)).toLong().coerceAtLeast(0L)
            val cSize = cSizeL.coerceAtMost(maxAvail).toInt()
            val payload = o + 8
            when (cid) {
                "fmt " -> if (cSize >= 16) {
                    audioFormat = bb.getShort(payload).toInt() and 0xFFFF
                    channels = (bb.getShort(payload + 2).toInt() and 0xFFFF).coerceAtLeast(1)
                    sampleRate = bb.getInt(payload + 4).coerceAtLeast(1000)
                    bitsPerSample = bb.getShort(payload + 14).toInt() and 0xFFFF
                    if (audioFormat == 0xFFFE && cSize >= 40) {
                        // WAVE_FORMAT_EXTENSIBLE: check subformat GUID first 2 bytes
                        audioFormat = bb.getShort(payload + 24).toInt() and 0xFFFF
                    }
                }
                "data" -> {
                    dataStart = payload
                    dataSize = cSize
                }
                "smpl" -> if (cSize >= 36) {
                    val midiNote = bb.getInt(payload + 12)
                    if (midiNote in 0..127) unityNote = midiNote
                    val numLoops = bb.getInt(payload + 28)
                    if (numLoops > 0 && cSize >= 36 + 24) {
                        loopStart = bb.getInt(payload + 36 + 8)
                        loopEnd = bb.getInt(payload + 36 + 12)
                    }
                }
            }
            val next = o.toLong() + 8L + cSizeL + (cSizeL and 1L)
            if (next <= o.toLong() || next >= bytes.size.toLong()) break
            o = next.toInt()
        }

        if (dataStart < 0 || dataSize <= 0) {
            throw IllegalArgumentException("El WAV no contiene datos de audio (chunk data)")
        }

        val bytesPerSample = (bitsPerSample / 8).coerceAtLeast(1)
        val frameStride = bytesPerSample * channels
        val frames = dataSize / frameStride
        if (frames <= 0) {
            throw IllegalArgumentException("El WAV no contiene frames de audio")
        }

        fun readSampleNorm(pos: Int): Short {
            return when {
                audioFormat == 3 && bitsPerSample == 32 -> {
                    val f = bb.getFloat(pos)
                    val safe = if (f.isFinite()) f else 0f
                    (safe * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                }
                audioFormat == 3 && bitsPerSample == 64 -> {
                    val d = bb.getDouble(pos)
                    val safe = if (d.isFinite()) d else 0.0
                    (safe * 32767.0).roundToInt().coerceIn(-32768, 32767).toShort()
                }
                bitsPerSample == 8 -> {
                    val u = bytes[pos].toInt() and 0xFF
                    ((u - 128) shl 8).toShort()
                }
                bitsPerSample == 16 -> bb.getShort(pos)
                bitsPerSample == 24 -> {
                    val b0 = bytes[pos].toInt() and 0xFF
                    val b1 = bytes[pos + 1].toInt() and 0xFF
                    val b2 = bytes[pos + 2].toInt() // signed MSB
                    ((b0 or (b1 shl 8) or (b2 shl 16)) shr 8).coerceIn(-32768, 32767).toShort()
                }
                bitsPerSample == 32 -> {
                    (bb.getInt(pos) shr 16).coerceIn(-32768, 32767).toShort()
                }
                else -> 0
            }
        }

        val left = ShortArray(frames)
        val right = if (channels >= 2) ShortArray(frames) else null

        var p = dataStart
        for (i in 0 until frames) {
            left[i] = readSampleNorm(p)
            if (right != null) {
                right[i] = readSampleNorm(p + bytesPerSample)
            }
            p += frameStride
        }

        val ls = if (loopStart in 0 until frames) loopStart else -1
        val le = if (loopEnd in (ls + 1)..frames) loopEnd else -1

        return DecodedWav(
            left = left,
            right = right,
            sampleRate = sampleRate,
            unityNote = unityNote,
            loopStart = ls,
            loopEnd = le
        )
    }

    /** De-interleaves PCM16 interleaved samples into separate L and optional R arrays. */
    fun deinterleavePcm16(interleaved: ShortArray, channels: Int): Pair<ShortArray, ShortArray?> {
        if (channels <= 1) return interleaved to null
        val frames = interleaved.size / channels
        val l = ShortArray(frames)
        val r = ShortArray(frames)
        var idx = 0
        for (i in 0 until frames) {
            l[i] = interleaved[idx]
            r[i] = interleaved[idx + 1]
            idx += channels
        }
        return l to r
    }
}
