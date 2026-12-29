package org.bodriodroid.clientdwp.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder

object MidiParser {

    private data class RawMidiEvent(
        val tick: Long,
        val tempo: Int? = null,
        val note: Int? = null,
        val velocity: Int = 0,
        val channel: Int = 0
    )

    fun parse(buf: ByteArray, fileName: String): MidiFileInfo {
        if (buf.size < 14) throw IllegalArgumentException("Archivo MIDI inválido")
        val dv = ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN)
        fun str(o: Int, n: Int): String = String(buf, o, n, Charsets.ISO_8859_1)

        if (str(0, 4) != "MThd") {
            throw IllegalArgumentException("No es un archivo MIDI válido (falta MThd)")
        }
        val format = dv.getShort(8).toInt() and 0xFFFF
        val nTracks = dv.getShort(10).toInt() and 0xFFFF
        val division = (dv.getShort(12).toInt() and 0xFFFF).coerceAtLeast(1)

        var o = 14
        val events = ArrayList<RawMidiEvent>()

        for (t in 0 until nTracks) {
            if (o + 8 > buf.size) break
            val chunkId = str(o, 4)
            val len = dv.getInt(o + 4)
            if (len < 0) break
            val end = (o + 8 + len).coerceAtMost(buf.size)
            if (chunkId != "MTrk") {
                o = end
                continue
            }
            var p = o + 8
            var tick = 0L
            var status = 0

            fun vlq(): Int {
                var v = 0
                var count = 0
                while (p < end && count < 4) {
                    val b = buf[p++].toInt() and 0xFF
                    v = (v shl 7) or (b and 0x7F)
                    count++
                    if ((b and 0x80) == 0) break
                }
                return v
            }

            while (p < end) {
                tick += vlq().toLong()
                if (p >= end) break
                val b = buf[p].toInt() and 0xFF
                if ((b and 0x80) != 0) {
                    if (b >= 0xF8) {
                        // System real-time message: skip without clearing running status
                        p++
                        continue
                    }
                    status = b
                    p++
                }
                if (status == 0) {
                    p++
                    continue
                }
                val type = status and 0xF0
                val ch = status and 0x0F
                when {
                    status == 0xFF -> {
                        if (p >= end) break
                        val meta = buf[p++].toInt() and 0xFF
                        val mlen = vlq()
                        if (meta == 0x51 && mlen == 3 && p + 3 <= end) {
                            val tempo = ((buf[p].toInt() and 0xFF) shl 16) or
                                ((buf[p + 1].toInt() and 0xFF) shl 8) or
                                (buf[p + 2].toInt() and 0xFF)
                            events.add(RawMidiEvent(tick = tick, tempo = tempo))
                        }
                        p = (p + mlen).coerceAtMost(end)
                    }
                    status == 0xF0 || status == 0xF7 -> {
                        val slen = vlq()
                        p = (p + slen).coerceAtMost(end)
                    }
                    type == 0x90 || type == 0x80 -> {
                        if (p + 2 > end) break
                        val note = buf[p].toInt() and 0xFF
                        val vel = buf[p + 1].toInt() and 0xFF
                        p += 2
                        events.add(
                            RawMidiEvent(
                                tick = tick,
                                note = note,
                                velocity = if (type == 0x90) vel else 0,
                                channel = ch
                            )
                        )
                    }
                    type == 0xC0 || type == 0xD0 -> p = (p + 1).coerceAtMost(end)
                    else -> p = (p + 2).coerceAtMost(end)
                }
            }
            o = end
        }

        events.sortWith(compareBy<RawMidiEvent>({ it.tick }, { if (it.tempo != null) 0 else 1 }))
        var tempo = 500_000.0
        var lastTick = 0L
        var seconds = 0.0
        val notes = ArrayList<MidiNoteEvent>()

        for (e in events) {
            seconds += (e.tick - lastTick) * (tempo / 1_000_000.0) / division
            lastTick = e.tick
            e.tempo?.let { tempo = it.toDouble() }
            if (e.note != null && e.velocity > 0) {
                notes.add(
                    MidiNoteEvent(
                        timeSec = seconds,
                        note = e.note,
                        velocity = e.velocity,
                        channel = e.channel
                    )
                )
            }
        }

        return MidiFileInfo(
            fileName = fileName,
            format = format,
            tracks = nTracks,
            division = division,
            durationSec = seconds,
            notes = notes
        )
    }
}
