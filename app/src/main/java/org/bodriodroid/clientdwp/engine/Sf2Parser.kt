package org.bodriodroid.clientdwp.engine

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

object Sf2Parser {

    private data class ChunkSlice(val off: Int, val size: Int)
    private data class FileChunkSlice(val off: Long, val size: Long)

    /** Parses an SF2 directly from disk without loading the multi-GB `smpl` audio block into RAM. */
    fun parseFile(file: File, fileName: String): Sf2Data {
        val fileLen = file.length()
        if (fileLen < 16L) throw IllegalArgumentException("Archivo SF2 demasiado pequeño")
        RandomAccessFile(file, "r").use { raf ->
            fun readAscii(pos: Long, n: Int): String {
                val tmp = ByteArray(n)
                raf.seek(pos)
                val r = raf.read(tmp, 0, n)
                if (r <= 0) return ""
                val sb = StringBuilder(r)
                for (i in 0 until r) {
                    val c = tmp[i].toInt() and 0xFF
                    if (c == 0) break
                    sb.append(c.toChar())
                }
                return sb.toString().trim()
            }

            fun readUInt32LE(pos: Long): Long {
                val tmp = ByteArray(4)
                raf.seek(pos)
                if (raf.read(tmp, 0, 4) < 4) return -1L
                return (tmp[0].toLong() and 0xFFL) or
                    ((tmp[1].toLong() and 0xFFL) shl 8) or
                    ((tmp[2].toLong() and 0xFFL) shl 16) or
                    ((tmp[3].toLong() and 0xFFL) shl 24)
            }

            if (readAscii(0L, 4) != "RIFF" || readAscii(8L, 4) != "sfbk") {
                throw IllegalArgumentException("No es un archivo SoundFont 2 (.sf2) válido")
            }

            var smpl: FileChunkSlice? = null
            val pdta = HashMap<String, FileChunkSlice>()

            fun walk(start: Long, end: Long) {
                var o = start
                while (o + 8L <= end && o + 8L <= fileLen) {
                    val cid = readAscii(o, 4)
                    val size = readUInt32LE(o + 4L)
                    if (size < 0L) break
                    val chunkEnd = (o + 8L + size).coerceAtMost(fileLen)
                    if (cid == "LIST" && o + 12L <= chunkEnd) {
                        val type = readAscii(o + 8L, 4)
                        if (type == "pdta") {
                            var p = o + 12L
                            while (p + 8L <= chunkEnd) {
                                val sid = readAscii(p, 4)
                                val ss = readUInt32LE(p + 4L)
                                if (ss < 0L) break
                                pdta[sid] = FileChunkSlice(p + 8L, ss.coerceAtMost(chunkEnd - (p + 8L)))
                                p += 8L + ss + (ss and 1L)
                            }
                        } else if (type == "sdta") {
                            // Inspect sdta to locate smpl slice without reading its audio payload
                            walk(o + 12L, chunkEnd)
                        } else {
                            // Skip INFO or unknown lists immediately
                        }
                    } else if (cid == "smpl") {
                        smpl = FileChunkSlice(o + 8L, size.coerceAtMost(fileLen - (o + 8L)))
                    }
                    o += 8L + size + (size and 1L)
                }
            }

            walk(12L, fileLen)

            val smplChunk = smpl ?: throw IllegalArgumentException("El SF2 no contiene bloque de audio (smpl)")
            if (!pdta.containsKey("phdr")) {
                throw IllegalArgumentException("El SF2 no contiene tabla de presets (phdr)")
            }

            fun readChunkBytes(name: String): ByteArray? {
                val c = pdta[name] ?: return null
                if (c.size <= 0L || c.size > 64L * 1024L * 1024L) return ByteArray(0)
                val out = ByteArray(c.size.toInt())
                raf.seek(c.off)
                raf.readFully(out)
                return out
            }

            fun readAsciiBuf(buf: ByteArray, o: Int, n: Int): String {
                val sb = StringBuilder(n)
                for (i in 0 until n) {
                    val idx = o + i
                    if (idx >= buf.size) break
                    val c = buf[idx].toInt() and 0xFF
                    if (c == 0) break
                    sb.append(c.toChar())
                }
                return sb.toString().trim()
            }

            fun <T> readRecords(name: String, recSize: Int, mapper: (Int, Int, ByteArray, ByteBuffer) -> T): List<T> {
                val raw = readChunkBytes(name) ?: return emptyList()
                val dv = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
                val count = raw.size / recSize
                val list = ArrayList<T>(count)
                for (i in 0 until count) {
                    list.add(mapper(i, i * recSize, raw, dv))
                }
                return list
            }

            val presets = readRecords("phdr", 38) { idx, o, raw, dv ->
                Sf2Preset(
                    index = idx,
                    name = readAsciiBuf(raw, o, 20),
                    program = dv.getShort(o + 20).toInt() and 0xFFFF,
                    bank = dv.getShort(o + 22).toInt() and 0xFFFF,
                    bag = dv.getShort(o + 24).toInt() and 0xFFFF
                )
            }
            val pbags = readRecords("pbag", 4) { _, o, _, dv ->
                Sf2Bag(dv.getShort(o).toInt() and 0xFFFF, dv.getShort(o + 2).toInt() and 0xFFFF)
            }
            val pgens = readRecords("pgen", 4) { _, o, raw, dv ->
                Sf2Gen(
                    op = dv.getShort(o).toInt() and 0xFFFF,
                    amt = dv.getShort(o + 2).toInt(),
                    lo = raw[o + 2].toInt() and 0xFF,
                    hi = raw[o + 3].toInt() and 0xFF
                )
            }
            val instruments = readRecords("inst", 22) { idx, o, raw, dv ->
                Sf2Instrument(idx, readAsciiBuf(raw, o, 20), dv.getShort(o + 20).toInt() and 0xFFFF)
            }
            val ibags = readRecords("ibag", 4) { _, o, _, dv ->
                Sf2Bag(dv.getShort(o).toInt() and 0xFFFF, dv.getShort(o + 2).toInt() and 0xFFFF)
            }
            val igens = readRecords("igen", 4) { _, o, raw, dv ->
                Sf2Gen(
                    op = dv.getShort(o).toInt() and 0xFFFF,
                    amt = dv.getShort(o + 2).toInt(),
                    lo = raw[o + 2].toInt() and 0xFF,
                    hi = raw[o + 3].toInt() and 0xFF
                )
            }
            val samples = readRecords("shdr", 46) { idx, o, raw, dv ->
                Sf2Sample(
                    index = idx,
                    name = readAsciiBuf(raw, o, 20),
                    start = dv.getInt(o + 20),
                    end = dv.getInt(o + 24),
                    loopStart = dv.getInt(o + 28),
                    loopEnd = dv.getInt(o + 32),
                    rate = dv.getInt(o + 36),
                    root = raw[o + 40].toInt() and 0xFF,
                    corr = raw[o + 41].toInt(),
                    link = dv.getShort(o + 42).toInt() and 0xFFFF,
                    type = dv.getShort(o + 44).toInt() and 0xFFFF
                )
            }

            return Sf2Data(
                source = FileSampleSource(file),
                fileName = fileName,
                smplOffset = smplChunk.off,
                smplSize = smplChunk.size,
                presets = presets,
                pbags = pbags,
                pgens = pgens,
                instruments = instruments,
                ibags = ibags,
                igens = igens,
                samples = samples
            )
        }
    }

    fun parse(buf: ByteArray, fileName: String): Sf2Data {
        if (buf.size < 16) throw IllegalArgumentException("Archivo SF2 demasiado pequeño")
        val dv = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)

        fun readAscii(o: Int, n: Int): String {
            val sb = StringBuilder(n)
            for (i in 0 until n) {
                val idx = o + i
                if (idx >= buf.size) break
                val c = buf[idx].toInt() and 0xFF
                if (c == 0) break
                sb.append(c.toChar())
            }
            return sb.toString().trim()
        }

        if (readAscii(0, 4) != "RIFF" || readAscii(8, 4) != "sfbk") {
            throw IllegalArgumentException("No es un archivo SoundFont 2 (.sf2) válido")
        }

        var smpl: ChunkSlice? = null
        val pdta = HashMap<String, ChunkSlice>()

        fun walk(start: Int, end: Int) {
            var o = start
            while (o + 8 <= end && o + 8 <= buf.size) {
                val cid = readAscii(o, 4)
                val sizeL = dv.getInt(o + 4).toLong() and 0xFFFF_FFFFL
                val maxAvail = (buf.size - (o + 8)).toLong().coerceAtLeast(0L)
                val size = sizeL.coerceAtMost(maxAvail).toInt()
                val chunkEnd = (o + 8 + size).coerceAtMost(buf.size)
                if (cid == "LIST" && o + 12 <= chunkEnd) {
                    val type = readAscii(o + 8, 4)
                    if (type == "pdta") {
                        var p = o + 12
                        while (p + 8 <= chunkEnd) {
                            val sid = readAscii(p, 4)
                            val ssL = dv.getInt(p + 4).toLong() and 0xFFFF_FFFFL
                            val ssMax = (chunkEnd - (p + 8)).toLong().coerceAtLeast(0L)
                            val ss = ssL.coerceAtMost(ssMax).toInt()
                            pdta[sid] = ChunkSlice(p + 8, ss)
                            p += 8 + ss + (ss and 1)
                        }
                    } else {
                        walk(o + 12, chunkEnd)
                    }
                } else if (cid == "smpl") {
                    smpl = ChunkSlice(o + 8, size)
                }
                val next = o.toLong() + 8L + sizeL + (sizeL and 1L)
                if (next >= buf.size.toLong() || next <= o.toLong()) break
                o = next.toInt()
            }
        }

        walk(12, buf.size)

        val smplChunk = smpl ?: throw IllegalArgumentException("El SF2 no contiene bloque de audio (smpl)")
        if (!pdta.containsKey("phdr")) {
            throw IllegalArgumentException("El SF2 no contiene tabla de presets (phdr)")
        }

        fun <T> readRecords(name: String, recSize: Int, mapper: (Int, Int) -> T): List<T> {
            val c = pdta[name] ?: return emptyList()
            val count = c.size / recSize
            val list = ArrayList<T>(count)
            for (i in 0 until count) {
                list.add(mapper(i, c.off + i * recSize))
            }
            return list
        }

        val presets = readRecords("phdr", 38) { idx, o ->
            Sf2Preset(
                index = idx,
                name = readAscii(o, 20),
                program = dv.getShort(o + 20).toInt() and 0xFFFF,
                bank = dv.getShort(o + 22).toInt() and 0xFFFF,
                bag = dv.getShort(o + 24).toInt() and 0xFFFF
            )
        }

        val pbags = readRecords("pbag", 4) { _, o ->
            Sf2Bag(
                gen = dv.getShort(o).toInt() and 0xFFFF,
                mod = dv.getShort(o + 2).toInt() and 0xFFFF
            )
        }

        val pgens = readRecords("pgen", 4) { _, o ->
            Sf2Gen(
                op = dv.getShort(o).toInt() and 0xFFFF,
                amt = dv.getShort(o + 2).toInt(),
                lo = buf[o + 2].toInt() and 0xFF,
                hi = buf[o + 3].toInt() and 0xFF
            )
        }

        val instruments = readRecords("inst", 22) { idx, o ->
            Sf2Instrument(
                index = idx,
                name = readAscii(o, 20),
                bag = dv.getShort(o + 20).toInt() and 0xFFFF
            )
        }

        val ibags = readRecords("ibag", 4) { _, o ->
            Sf2Bag(
                gen = dv.getShort(o).toInt() and 0xFFFF,
                mod = dv.getShort(o + 2).toInt() and 0xFFFF
            )
        }

        val igens = readRecords("igen", 4) { _, o ->
            Sf2Gen(
                op = dv.getShort(o).toInt() and 0xFFFF,
                amt = dv.getShort(o + 2).toInt(),
                lo = buf[o + 2].toInt() and 0xFF,
                hi = buf[o + 3].toInt() and 0xFF
            )
        }

        val samples = readRecords("shdr", 46) { idx, o ->
            Sf2Sample(
                index = idx,
                name = readAscii(o, 20),
                start = dv.getInt(o + 20),
                end = dv.getInt(o + 24),
                loopStart = dv.getInt(o + 28),
                loopEnd = dv.getInt(o + 32),
                rate = dv.getInt(o + 36),
                root = buf[o + 40].toInt() and 0xFF,
                corr = buf[o + 41].toInt(),
                link = dv.getShort(o + 42).toInt() and 0xFFFF,
                type = dv.getShort(o + 44).toInt() and 0xFFFF
            )
        }

        return Sf2Data(
            source = ByteArraySampleSource(buf),
            fileName = fileName,
            smplOffset = smplChunk.off.toLong(),
            smplSize = smplChunk.size.toLong(),
            presets = presets,
            pbags = pbags,
            pgens = pgens,
            instruments = instruments,
            ibags = ibags,
            igens = igens,
            samples = samples
        )
    }

    /** Returns non-terminal presets (excludes trailing EOP marker). */
    fun usablePresets(sf: Sf2Data): List<Sf2Preset> {
        if (sf.presets.size <= 1) return sf.presets
        val last = sf.presets.last()
        return if (last.name.equals("EOP", ignoreCase = true)) {
            sf.presets.dropLast(1)
        } else {
            sf.presets
        }
    }

    /** Counts instruments excluding trailing EOI sentinel if present. */
    fun usableInstrumentCount(sf: Sf2Data): Int {
        if (sf.instruments.isEmpty()) return 0
        return if (sf.instruments.last().name.equals("EOI", ignoreCase = true)) {
            (sf.instruments.size - 1).coerceAtLeast(0)
        } else sf.instruments.size
    }

    /** Counts samples excluding trailing EOS sentinel if present. */
    fun usableSampleCount(sf: Sf2Data): Int {
        if (sf.samples.isEmpty()) return 0
        return if (sf.samples.last().name.equals("EOS", ignoreCase = true)) {
            (sf.samples.size - 1).coerceAtLeast(0)
        } else sf.samples.size
    }

    fun presetDisplayName(p: Sf2Preset, useGmNames: Boolean): String {
        if (MidiTables.isDrumPreset(p.bank, p.name)) {
            val base = MidiTables.DRUM_KITS[p.program]
                ?: "Drum Kit ${p.program.toString().padStart(3, '0')}"
            return when {
                p.name.length > 2 && !p.name.equals(base, ignoreCase = true) -> "$base · ${p.name}"
                p.name.length > 2 -> p.name
                else -> base
            }
        }
        if (useGmNames && (p.name.length < 3 || p.name.startsWith("preset", ignoreCase = true))) {
            return MidiTables.gmName(p.program)
        }
        return p.name.ifBlank { MidiTables.gmName(p.program) }
    }

    /** Returns the primary SF2 instrument module name referenced by this preset (e.g. "Strings"). */
    fun primaryModuleName(sf: Sf2Data, p: Sf2Preset, useGmNames: Boolean): String {
        val pi = sf.presetPosByIndex[p.index] ?: -1
        if (pi >= 0) {
            val hasNext = pi + 1 < sf.presets.size
            val bagEnd = (if (hasNext) sf.presets[pi + 1].bag else sf.pbags.size)
                .coerceAtMost(sf.pbags.size)
            for (b in p.bag until bagEnd) {
                if (b < 0 || b >= sf.pbags.size) continue
                val gEnd = if (b + 1 < sf.pbags.size) sf.pbags[b + 1].gen else sf.pgens.size
                for (g in sf.pbags[b].gen until gEnd.coerceAtMost(sf.pgens.size)) {
                    val gen = sf.pgens[g]
                    if (gen.op == 41) {
                        val instIdx = gen.amt and 0xFFFF
                        val inst = sf.instruments.getOrNull(instIdx)
                        if (inst != null && inst.name.isNotBlank() && !inst.name.equals("EOI", ignoreCase = true)) {
                            return inst.name
                        }
                    }
                }
            }
        }
        return presetDisplayName(p, useGmNames)
    }

    fun zonesForPreset(sf: Sf2Data, p: Sf2Preset): List<Sf2Zone> {
        val pi = sf.presetPosByIndex[p.index] ?: return emptyList()
        val hasNext = pi + 1 < sf.presets.size
        val bagEnd = (if (hasNext) sf.presets[pi + 1].bag else sf.pbags.size)
            .coerceAtMost(sf.pbags.size)
        if (bagEnd <= p.bag) return emptyList()
        var pGlobal = emptyMap<Int, Sf2Gen>()
        val zones = ArrayList<Sf2Zone>()
        for (b in p.bag until bagEnd) {
            if (b < 0 || b >= sf.pbags.size) continue
            val gEnd = if (b + 1 < sf.pbags.size) sf.pbags[b + 1].gen else sf.pgens.size
            val gens = HashMap<Int, Sf2Gen>()
            for (g in sf.pbags[b].gen until gEnd.coerceAtMost(sf.pgens.size)) {
                val gen = sf.pgens[g]
                gens[gen.op] = gen
            }
            val instGen = gens[41]
            if (instGen == null) {
                if (b == p.bag) pGlobal = gens
                continue
            }
            val merged = HashMap<Int, Sf2Gen>(pGlobal)
            merged.putAll(gens)
            val instIdx = instGen.amt and 0xFFFF
            zones.addAll(zonesForInstrument(sf, instIdx, merged))
        }
        return zones
    }

    private fun zonesForInstrument(sf: Sf2Data, instIdx: Int, pGens: Map<Int, Sf2Gen>): List<Sf2Zone> {
        val inst = sf.instruments.getOrNull(instIdx) ?: return emptyList()
        val hasNext = instIdx + 1 < sf.instruments.size
        val bagEnd = (if (hasNext) sf.instruments[instIdx + 1].bag else sf.ibags.size)
            .coerceAtMost(sf.ibags.size)
        if (bagEnd <= inst.bag) return emptyList()
        var iGlobal = emptyMap<Int, Sf2Gen>()
        val rawZones = ArrayList<Sf2Zone>()

        for (b in inst.bag until bagEnd) {
            if (b < 0 || b >= sf.ibags.size) continue
            val gEnd = if (b + 1 < sf.ibags.size) sf.ibags[b + 1].gen else sf.igens.size
            val gens = HashMap<Int, Sf2Gen>()
            for (g in sf.ibags[b].gen until gEnd.coerceAtMost(sf.igens.size)) {
                val gen = sf.igens[g]
                gens[gen.op] = gen
            }
            val sampleGen = gens[53]
            if (sampleGen == null) {
                if (b == inst.bag) iGlobal = gens
                continue
            }
            val g = HashMap<Int, Sf2Gen>(iGlobal)
            g.putAll(gens)

            val sampleIdx = sampleGen.amt and 0xFFFF
            val sample = sf.samples.getOrNull(sampleIdx) ?: continue
            val sStartU = sample.start.toLong() and 0xFFFF_FFFFL
            val sEndU = sample.end.toLong() and 0xFFFF_FFFFL
            if (sEndU <= sStartU) continue

            fun sum(op: Int): Int = (g[op]?.amt ?: 0) + (pGens[op]?.amt ?: 0)
            fun has(op: Int): Boolean = g.containsKey(op) || pGens.containsKey(op)

            val iKey = g[43]
            val pKey = pGens[43]
            val keyLow = maxOf(iKey?.lo ?: 0, pKey?.lo ?: 0).coerceIn(0, 127)
            val keyHigh = minOf(iKey?.hi ?: 127, pKey?.hi ?: 127).coerceIn(0, 127)
            if (keyLow > keyHigh) continue

            val iVel = g[44]
            val pVel = pGens[44]
            val velLow = maxOf(iVel?.lo ?: 0, pVel?.lo ?: 0).coerceIn(0, 127)
            val velHigh = minOf(iVel?.hi ?: 127, pVel?.hi ?: 127).coerceIn(0, 127)
            if (velLow > velHigh) continue

            val modes = (g[54]?.amt ?: 0) and 3
            val overrideRoot = g[58]?.amt
            val root = if (overrideRoot != null && overrideRoot in 0..127) {
                overrideRoot
            } else if (sample.root in 0..127) {
                sample.root
            } else {
                60
            }

            rawZones.add(
                Sf2Zone(
                    sample = sample,
                    left = sample,
                    right = null,
                    moduleName = inst.name.ifBlank { sample.name },
                    keyLow = keyLow,
                    keyHigh = keyHigh,
                    velLow = velLow,
                    velHigh = velHigh,
                    root = root,
                    coarse = if (has(51)) sum(51) else 0,
                    fine = (if (has(52)) sum(52) else 0) + sample.corr,
                    attenDb = if (has(48)) sum(48) / 10f else 0f,
                    pan = if (has(17)) (sum(17) / 500f).coerceIn(-1f, 1f) else 0f,
                    loopMode = modes,
                    startOff = (if (has(0)) sum(0) else 0) + (if (has(4)) sum(4) * 32768 else 0),
                    endOff = (if (has(1)) sum(1) else 0) + (if (has(12)) sum(12) * 32768 else 0),
                    loopStartOff = (if (has(2)) sum(2) else 0) + (if (has(45)) sum(45) * 32768 else 0),
                    loopEndOff = (if (has(3)) sum(3) else 0) + (if (has(50)) sum(50) * 32768 else 0),
                    attack = if (has(34)) 2.0.pow(sum(34) / 1200.0).toFloat() else -1f,
                    decay = if (has(36)) 2.0.pow(sum(36) / 1200.0).toFloat() else -1f,
                    sustain = if (has(37)) 10.0.pow(-sum(37) / 200.0).toFloat().coerceIn(0f, 1f) else -1f,
                    release = if (has(38)) 2.0.pow(sum(38) / 1200.0).toFloat() else -1f
                )
            )
        }

        // Pair linked stereo samples (type 2 = left, 4 = right)
        val out = ArrayList<Sf2Zone>(rawZones.size)
        val used = BooleanArray(rawZones.size)
        for (i in rawZones.indices) {
            if (used[i]) continue
            val z = rawZones[i]
            if (z.sample.type == 2 || z.sample.type == 4) {
                val partnerIdx = rawZones.indices.firstOrNull { j ->
                    j != i && !used[j] && rawZones[j].sample.index == z.sample.link &&
                        rawZones[j].keyLow == z.keyLow && rawZones[j].keyHigh == z.keyHigh &&
                        rawZones[j].velLow == z.velLow && rawZones[j].velHigh == z.velHigh
                } ?: rawZones.indices.firstOrNull { j ->
                    j != i && !used[j] && rawZones[j].sample.index == z.sample.link
                }
                if (partnerIdx != null) {
                    used[partnerIdx] = true
                    used[i] = true
                    val partner = rawZones[partnerIdx]
                    val leftZone = if (z.sample.type == 2) z else partner
                    val rightZone = if (z.sample.type == 2) partner else z
                    // Average L/R pan so hard-left (-1) + hard-right (+1) becomes centered stereo (0)
                    val stereoPan = ((leftZone.pan + rightZone.pan) * 0.5f).coerceIn(-1f, 1f)
                    out.add(
                        leftZone.copy(
                            left = leftZone.sample,
                            right = rightZone.sample,
                            pan = stereoPan
                        )
                    )
                    continue
                }
            }
            used[i] = true
            out.add(z)
        }
        return out
    }

    /** Generates a compact in-memory SoundFont 2 demo with Piano, Strings, Bass, Kick, Snare, HiHat. */
    fun makeDemoSf2(): Sf2Data {
        val rate = 44100
        data class DemoDef(
            val name: String,
            val bank: Int,
            val program: Int,
            val wave: String,
            val root: Int,
            val key: Int? = null
        )

        val defs = listOf(
            DemoDef("Grand Piano", 0, 0, "triangle", 60),
            DemoDef("Strings", 0, 48, "saw", 60),
            DemoDef("Electric Bass", 0, 33, "sine", 36),
            DemoDef("Kick", 128, 0, "kick", 36, 36),
            DemoDef("Snare", 128, 0, "noise", 38, 38),
            DemoDef("HiHat", 128, 0, "hat", 42, 42)
        )

        val rng = Random(42)
        val sampleMeta = ArrayList<Sf2Sample>(defs.size)
        val sampleData = ArrayList<ShortArray>(defs.size)
        var offset = 0

        for ((idx, d) in defs.withIndex()) {
            val dur = if (d.bank == 128) 0.35 else 1.8
            val n = (rate * dur).toInt()
            val pcm = ShortArray(n)
            val freq = 440.0 * 2.0.pow((d.root - 69) / 12.0)
            for (i in 0 until n) {
                val t = i.toDouble() / rate
                val v = when (d.wave) {
                    "sine" -> sin(2.0 * PI * freq * t)
                    "triangle" -> (2.0 / PI) * asin(sin(2.0 * PI * freq * t))
                    "saw" -> {
                        // Gentle warm string blend (detuned saws)
                        val s1 = 2.0 * ((freq * t) % 1.0) - 1.0
                        val s2 = 2.0 * (((freq * 1.004) * t) % 1.0) - 1.0
                        (s1 + s2) * 0.45
                    }
                    "kick" -> sin(2.0 * PI * (120.0 * exp(-t * 18.0) + 42.0) * t) * exp(-t * 9.0)
                    "noise" -> (rng.nextDouble() * 2.0 - 1.0) * exp(-t * 16.0)
                    "hat" -> (rng.nextDouble() * 2.0 - 1.0) * exp(-t * 55.0)
                    else -> 0.0
                }
                val env = if (d.bank == 128) 1.0 else (t * 80.0).coerceAtMost(1.0) * exp(-t * 0.65)
                pcm[i] = (v * env * 20000.0).roundToInt().coerceIn(-32767, 32767).toShort()
            }
            sampleMeta.add(
                Sf2Sample(
                    index = idx,
                    name = d.name,
                    start = offset,
                    end = offset + n,
                    loopStart = offset + (n * 0.4).toInt(),
                    loopEnd = offset + (n * 0.9).toInt(),
                    rate = rate,
                    root = d.root,
                    corr = 0,
                    link = 0,
                    type = 1
                )
            )
            sampleData.add(pcm)
            offset += n + 46
        }

        val smplBytes = ByteArray(offset * 2)
        val smplBuf = ByteBuffer.wrap(smplBytes).order(ByteOrder.LITTLE_ENDIAN)
        for ((i, s) in sampleMeta.withIndex()) {
            val pcm = sampleData[i]
            for (j in pcm.indices) {
                smplBuf.putShort((s.start + j) * 2, pcm[j])
            }
        }

        fun chunk(id: String, data: ByteArray): ByteArray {
            val pad = data.size and 1
            val out = ByteArray(8 + data.size + pad)
            val b = id.toByteArray(Charsets.ISO_8859_1)
            System.arraycopy(b, 0, out, 0, 4)
            ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).putInt(4, data.size)
            System.arraycopy(data, 0, out, 8, data.size)
            return out
        }

        fun concat(parts: List<ByteArray>): ByteArray {
            val os = ByteArrayOutputStream()
            for (p in parts) os.write(p)
            return os.toByteArray()
        }

        fun list(type: String, data: ByteArray): ByteArray =
            chunk("LIST", concat(listOf(type.toByteArray(Charsets.ISO_8859_1), data)))

        fun name20(s: String): ByteArray {
            val b = ByteArray(20)
            val raw = s.toByteArray(Charsets.ISO_8859_1)
            System.arraycopy(raw, 0, b, 0, raw.size.coerceAtMost(19))
            return b
        }

        val phdrParts = defs.mapIndexed { i, d ->
            val b = ByteArray(38)
            System.arraycopy(name20(d.name), 0, b, 0, 20)
            val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            bb.putShort(20, d.program.toShort())
            bb.putShort(22, d.bank.toShort())
            bb.putShort(24, i.toShort())
            b
        } + listOf(ByteArray(38).also {
            System.arraycopy(name20("EOP"), 0, it, 0, 20)
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putShort(24, defs.size.toShort())
        })

        val pbag = ByteArray((defs.size + 1) * 4).also { arr ->
            val bb = ByteBuffer.wrap(arr).order(ByteOrder.LITTLE_ENDIAN)
            for (i in defs.indices) bb.putShort(i * 4, i.toShort())
            bb.putShort(defs.size * 4, defs.size.toShort())
        }

        val pgen = ByteArray(defs.size * 4).also { arr ->
            val bb = ByteBuffer.wrap(arr).order(ByteOrder.LITTLE_ENDIAN)
            for (i in defs.indices) {
                bb.putShort(i * 4, 41.toShort())
                bb.putShort(i * 4 + 2, i.toShort())
            }
        }

        val instParts = defs.mapIndexed { i, d ->
            val b = ByteArray(22)
            System.arraycopy(name20(d.name), 0, b, 0, 20)
            ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).putShort(20, i.toShort())
            b
        } + listOf(ByteArray(22).also {
            System.arraycopy(name20("EOI"), 0, it, 0, 20)
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putShort(20, defs.size.toShort())
        })

        val ibag = ByteArray((defs.size + 1) * 4).also { arr ->
            val bb = ByteBuffer.wrap(arr).order(ByteOrder.LITTLE_ENDIAN)
            for (i in defs.indices) bb.putShort(i * 4, (i * 5).toShort())
            bb.putShort(defs.size * 4, (defs.size * 5).toShort())
        }

        val igenParts = ArrayList<ByteArray>()
        defs.forEachIndexed { i, d ->
            val keyLo = d.key ?: 0
            val keyHi = d.key ?: 127
            val gens = listOf(
                43 to (keyLo or (keyHi shl 8)),
                44 to (1 or (127 shl 8)),
                54 to (if (d.bank == 128) 0 else 1),
                58 to d.root,
                53 to i
            )
            for ((op, value) in gens) {
                val b = ByteArray(4)
                val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
                bb.putShort(0, op.toShort())
                bb.putShort(2, (value and 0xFFFF).toShort())
                igenParts.add(b)
            }
        }

        val shdrParts = sampleMeta.map { s ->
            val b = ByteArray(46)
            System.arraycopy(name20(s.name), 0, b, 0, 20)
            val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            bb.putInt(20, s.start)
            bb.putInt(24, s.end)
            bb.putInt(28, s.loopStart)
            bb.putInt(32, s.loopEnd)
            bb.putInt(36, s.rate)
            b[40] = s.root.toByte()
            bb.putShort(44, 1.toShort())
            b
        } + listOf(ByteArray(46).also { System.arraycopy(name20("EOS"), 0, it, 0, 20) })

        val pdta = concat(
            listOf(
                chunk("phdr", concat(phdrParts)),
                chunk("pbag", pbag),
                chunk("pmod", ByteArray(10)),
                chunk("pgen", pgen),
                chunk("inst", concat(instParts)),
                chunk("ibag", ibag),
                chunk("imod", ByteArray(10)),
                chunk("igen", concat(igenParts)),
                chunk("shdr", concat(shdrParts))
            )
        )

        val body = concat(
            listOf(
                "sfbk".toByteArray(Charsets.ISO_8859_1),
                list("INFO", chunk("INAM", "Demo SF2\u0000".toByteArray(Charsets.ISO_8859_1))),
                list("sdta", chunk("smpl", smplBytes)),
                list("pdta", pdta)
            )
        )

        val riff = ByteArray(8 + body.size)
        System.arraycopy("RIFF".toByteArray(Charsets.ISO_8859_1), 0, riff, 0, 4)
        ByteBuffer.wrap(riff).order(ByteOrder.LITTLE_ENDIAN).putInt(4, body.size)
        System.arraycopy(body, 0, riff, 8, body.size)
        return parse(riff, "demo.sf2")
    }
}
