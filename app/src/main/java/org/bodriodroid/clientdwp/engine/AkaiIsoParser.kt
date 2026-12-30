package org.bodriodroid.clientdwp.engine

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Real Akai S1000 / S3000 disc image (`.iso`) parser backed by `RandomAccessFile`
 * so multi-hundred-MB Akai CD images are scanned and converted with minimal RAM.
 *
 * Reference layout matches ConvertWithMoss's Akai S1000/S3000 disk reader.
 */
object AkaiIsoParser {

    const val BLOCK_SIZE = 8192

    // Akai CD-ROMs can hold more than 9 partitions (e.g. 13 on some discs);
    // only use a generous sanity cap so a corrupt size field cannot loop forever.
    private const val MAX_PARTITIONS = 64

    // A volume directory is a FAT chain of 24-byte entries and can span many
    // blocks; reading only 2 blocks hid every file past ~682 entries.
    private const val MAX_DIR_BLOCKS = 64
    private const val VOL_DIR_OFFSET = 0x00CA
    private const val VOL_ENTRY_SIZE = 16
    private const val VOL_MAX_ENTRIES = 100
    private const val FAT_OFFSET = 0x070A
    private const val FILE_ENTRY_SIZE = 24

    data class AkaiVolumeRef(
        val name: String,
        val partitionOffset: Long,
        val startBlock: Int,
        val type: Int
    )

    data class AkaiFileRef(
        val name: String,
        val volumeName: String,
        val partitionOffset: Long,
        val startBlock: Int,
        val lengthBytes: Int,
        val type: Int // 0x70=S1000 prog, 0x73=S1000 sample, 0xF0=S3000 prog, 0xF3=S3000 sample
    ) {
        val isProgram: Boolean get() = type == 0x70 || type == 0xF0 || type == 'p'.code
        val isSample: Boolean get() = type == 0x73 || type == 0xF3 || type == 's'.code
        val isS3000: Boolean get() = type == 0xF0 || type == 0xF3
    }

    data class DiscIndex(
        val volumes: List<AkaiVolumeRef>,
        val programs: List<AkaiFileRef>,
        val samples: List<AkaiFileRef>,
        val partitionCount: Int = 0
    ) {
        /** Total bytes of sample data stored on the disc (before any selection). */
        val totalSampleBytes: Long get() = samples.sumOf { it.lengthBytes.toLong() }
    }

    private fun decodeAkaiChar(b: Int): Char = when (b and 0xFF) {
        in 0..9 -> ('0'.code + b).toChar()
        10 -> ' '
        in 11..36 -> ('A'.code + (b - 11)).toChar()
        37 -> '#'
        38 -> '+'
        39 -> '-'
        40 -> '.'
        in 32..126 -> b.toChar()
        else -> ' '
    }

    fun decodeAkaiName(buf: ByteArray, offset: Int = 0, len: Int = 12): String {
        val sb = StringBuilder(len)
        for (i in 0 until len) {
            if (offset + i >= buf.size) break
            sb.append(decodeAkaiChar(buf[offset + i].toInt() and 0xFF))
        }
        return sb.toString().trim()
    }

    private fun readUInt16LE(raf: RandomAccessFile, pos: Long): Int {
        raf.seek(pos)
        val b0 = raf.read()
        val b1 = raf.read()
        if (b0 < 0 || b1 < 0) return -1
        return (b0 and 0xFF) or ((b1 and 0xFF) shl 8)
    }

    private fun readFileChain(
        raf: RandomAccessFile,
        partitionOffset: Long,
        startBlock: Int,
        maxBytes: Int
    ): ByteArray {
        val out = ByteArrayOutputStream(maxBytes.coerceAtMost(2 * 1024 * 1024))
        val blockBuf = ByteArray(BLOCK_SIZE)
        var block = startBlock
        var guard = 0
        val maxBlocks = (maxBytes / BLOCK_SIZE) + 8
        val fileLen = raf.length()

        while (guard < maxBlocks && out.size() < maxBytes) {
            val pos = partitionOffset + block.toLong() * BLOCK_SIZE.toLong()
            if (pos < 0L || pos >= fileLen) break
            raf.seek(pos)
            val toRead = (maxBytes - out.size()).coerceAtMost(BLOCK_SIZE)
            val r = raf.read(blockBuf, 0, toRead)
            if (r <= 0) break
            out.write(blockBuf, 0, r)
            if (out.size() >= maxBytes) break

            val next = readUInt16LE(raf, partitionOffset + FAT_OFFSET + block.toLong() * 2L)
            if (next <= 0 || next >= 0x4000) break // 0x0000=free, 0x4000=reserved, 0x8000/0xC000=EOF
            block = next
            guard++
        }
        return out.toByteArray()
    }

    /** Scans partitions, volumes, programs, and samples in an Akai S1000/S3000 ISO. */
    fun indexDisc(isoFile: File): DiscIndex {
        val fileLen = isoFile.length()
        if (fileLen < BLOCK_SIZE.toLong() * 2L) {
            throw IllegalArgumentException("Imagen ISO demasiado pequeña para ser un disco Akai")
        }

        val volumes = ArrayList<AkaiVolumeRef>()
        val programs = ArrayList<AkaiFileRef>()
        val samples = ArrayList<AkaiFileRef>()

        var partitionCount = 0
        RandomAccessFile(isoFile, "r").use { raf ->
            var partOffset = 0L
            for (pIdx in 0 until MAX_PARTITIONS) {
                if (partOffset + FAT_OFFSET + 64L > fileLen) break
                val sizeBlocks = readUInt16LE(raf, partOffset)
                // 0x8000 / 0x0FFF / 0xFFFF mark the end of the partition table.
                if (sizeBlocks <= 1 || sizeBlocks == 0x8000 || sizeBlocks >= 0xFFFE) break
                partitionCount++
                val partEnd = (partOffset + sizeBlocks.toLong() * BLOCK_SIZE.toLong()).coerceAtMost(fileLen)
                if (partEnd <= partOffset + BLOCK_SIZE.toLong()) break

                val volDir = ByteArray(VOL_MAX_ENTRIES * VOL_ENTRY_SIZE)
                raf.seek(partOffset + VOL_DIR_OFFSET)
                val vr = raf.read(volDir)
                if (vr >= VOL_ENTRY_SIZE) {
                    val vCount = vr / VOL_ENTRY_SIZE
                    for (vi in 0 until vCount) {
                        val vo = vi * VOL_ENTRY_SIZE
                        val vType = (volDir[vo + 12].toInt() and 0xFF) or ((volDir[vo + 13].toInt() and 0xFF) shl 8)
                        val vStartBlock = (volDir[vo + 14].toInt() and 0xFF) or ((volDir[vo + 15].toInt() and 0xFF) shl 8)
                        if (vType == 0 || vStartBlock <= 0) continue
                        val vName = decodeAkaiName(volDir, vo, 12).ifBlank { "VOL_${vi + 1}" }
                        volumes.add(AkaiVolumeRef(vName, partOffset, vStartBlock, vType))

                        // Follow the whole directory chain, not just the first
                        // two blocks: entries continue seamlessly across blocks.
                        val dirBytes = readFileChain(raf, partOffset, vStartBlock, BLOCK_SIZE * MAX_DIR_BLOCKS)
                        val fCount = dirBytes.size / FILE_ENTRY_SIZE
                        for (fi in 0 until fCount) {
                            val fo = fi * FILE_ENTRY_SIZE
                            val fType = dirBytes[fo + 16].toInt() and 0xFF
                            if (fType == 0) continue
                            val fLen = (dirBytes[fo + 17].toInt() and 0xFF) or
                                ((dirBytes[fo + 18].toInt() and 0xFF) shl 8) or
                                ((dirBytes[fo + 19].toInt() and 0xFF) shl 16)
                            val fStart = (dirBytes[fo + 20].toInt() and 0xFF) or
                                ((dirBytes[fo + 21].toInt() and 0xFF) shl 8)
                            if (fLen <= 0 || fStart <= 0) continue
                            val fName = decodeAkaiName(dirBytes, fo, 12).ifBlank { "FILE_$fi" }
                            val ref = AkaiFileRef(fName, vName, partOffset, fStart, fLen, fType)
                            when {
                                ref.isProgram -> programs.add(ref)
                                ref.isSample -> samples.add(ref)
                            }
                        }
                    }
                }
                partOffset += sizeBlocks.toLong() * BLOCK_SIZE.toLong()
            }
        }

        if (volumes.isEmpty() && programs.isEmpty() && samples.isEmpty()) {
            throw IllegalArgumentException(
                "No se detectó tabla de particiones Akai S1000/S3000 válida en esta imagen ISO."
            )
        }
        return DiscIndex(volumes, programs, samples, partitionCount)
    }

    private data class DecodedAkaiSample(
        val name: String,
        val rate: Int,
        val root: Int,
        val corr: Int,
        val pcm: ShortArray,
        val loopStart: Int,
        val loopEnd: Int,
        val hasLoop: Boolean
    )

    private fun parseAkaiSample(bytes: ByteArray, fallbackName: String, isS3000: Boolean = false): DecodedAkaiSample? {
        // S3000 sample headers are 192 bytes, S1000 headers are 150 bytes.
        val headerSize = if (isS3000) 192 else 150
        if (bytes.size <= headerSize) return null
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val root = (bytes[2].toInt() and 0xFF).let { if (it in 21..127) it else 60 }
        val name = decodeAkaiName(bytes, 3, 12).ifBlank { fallbackName }
        val declaredLen = bb.getInt(26).coerceAtLeast(0)
        val playStart = bb.getInt(30).coerceAtLeast(0)
        val playEnd = bb.getInt(34).coerceAtLeast(0)
        val loopLength = bb.getInt(38).coerceAtLeast(0)
        val rate = (bb.getShort(138).toInt() and 0xFFFF).let { if (it in 8000..96000) it else 44100 }
        val fineTune = bytes[21].toInt()

        val pcmOffset = headerSize
        val availableFrames = (bytes.size - pcmOffset) / 2
        if (availableFrames <= 1) return null
        val startF = playStart.coerceIn(0, availableFrames - 1)
        val rawEnd = when {
            playEnd in (startF + 1)..availableFrames -> playEnd
            declaredLen in (startF + 1)..availableFrames -> declaredLen
            else -> availableFrames
        }
        val frameCount = (rawEnd - startF).coerceAtLeast(1)
        val pcm = ShortArray(frameCount)
        var pos = pcmOffset + startF * 2
        for (i in 0 until frameCount) {
            pcm[i] = bb.getShort(pos)
            pos += 2
        }

        val hasLoop = loopLength in 16 until frameCount
        val ls = if (hasLoop) (frameCount - loopLength).coerceIn(0, frameCount - 2) else 0
        val le = if (hasLoop) frameCount else 0

        return DecodedAkaiSample(
            name = name,
            rate = rate,
            root = root,
            corr = fineTune.coerceIn(-50, 50),
            pcm = pcm,
            loopStart = ls,
            loopEnd = le,
            hasLoop = hasLoop
        )
    }

    /**
     * Converts selected Akai programs (or raw samples if none selected/available) into a full
     * [Sf2Data] so they can be exported to **SF2**, **DWP**, **SFZ**, **WAV**, or auditioned!
     */
    fun loadProgramsAsSf2(
        isoFile: File,
        index: DiscIndex,
        selectedProgramIndices: Set<Int>?,
        displayName: String = isoFile.name,
        isCancelled: () -> Boolean = { false }
    ): Sf2Data {
        // Sample names repeat across volumes/partitions, so look them up in the
        // program's own volume first and only fall back to a disc-wide match.
        fun sampleKey(partitionOffset: Long, volumeName: String, name: String) =
            "$partitionOffset|${volumeName.uppercase()}|${name.uppercase()}"
        val sampleByVolumeAndName = index.samples.associateBy {
            sampleKey(it.partitionOffset, it.volumeName, it.name)
        }
        val sampleByName = HashMap<String, AkaiFileRef>()
        for (s in index.samples) sampleByName.putIfAbsent(s.name.uppercase(), s)
        val targetPrograms = if (selectedProgramIndices.isNullOrEmpty()) {
            index.programs
        } else {
            index.programs.filterIndexed { i, _ -> selectedProgramIndices.contains(i) }
        }

        val smplOut = ByteArrayOutputStream()
        val sfSamples = ArrayList<Sf2Sample>()
        val presets = ArrayList<Sf2Preset>()
        val pbags = ArrayList<Sf2Bag>()
        val pgens = ArrayList<Sf2Gen>()
        val instruments = ArrayList<Sf2Instrument>()
        val ibags = ArrayList<Sf2Bag>()
        val igens = ArrayList<Sf2Gen>()
        val sampleIdxCache = HashMap<String, Int>()
        var sampleCursor = 0

        fun addSample(s: DecodedAkaiSample, cacheKey: String): Int {
            // Key by the source file, not just the name: different volumes can
            // hold different audio under the same sample name.
            sampleIdxCache[cacheKey]?.let { return it }
            val start = sampleCursor
            val raw = ByteArray(s.pcm.size * 2)
            var bi = 0
            for (v in s.pcm) {
                val sv = v.toInt()
                raw[bi++] = (sv and 0xFF).toByte()
                raw[bi++] = ((sv shr 8) and 0xFF).toByte()
            }
            smplOut.write(raw)
            smplOut.write(ByteArray(46 * 2))
            val end = start + s.pcm.size
            sampleCursor = end + 46
            val idx = sfSamples.size
            sfSamples.add(
                Sf2Sample(
                    index = idx,
                    name = s.name.take(19),
                    start = start,
                    end = end,
                    loopStart = start + s.loopStart,
                    loopEnd = start + s.loopEnd,
                    rate = s.rate,
                    root = s.root,
                    corr = s.corr,
                    link = 0,
                    type = 1
                )
            )
            sampleIdxCache[cacheKey] = idx
            return idx
        }

        RandomAccessFile(isoFile, "r").use { raf ->
            if (targetPrograms.isNotEmpty()) {
                for ((pIdx, progRef) in targetPrograms.withIndex()) {
                    if (isCancelled()) throw java.util.concurrent.CancellationException("ISO load cancelled")
                    val pBytes = readFileChain(raf, progRef.partitionOffset, progRef.startBlock, progRef.lengthBytes)
                    val hdrSize = if (progRef.isS3000) 192 else 150
                    val kgSize = if (progRef.isS3000) 192 else 150
                    if (pBytes.size < hdrSize) continue
                    val numKgs = (pBytes[42].toInt() and 0xFF).coerceAtLeast(0)
                    val instStartBag = ibags.size
                    var addedZones = 0

                    for (k in 0 until numKgs) {
                        val ko = hdrSize + k * kgSize
                        if (ko + kgSize > pBytes.size) break
                        val keyLo = (pBytes[ko + 3].toInt() and 0xFF).coerceIn(0, 127)
                        val keyHi = (pBytes[ko + 4].toInt() and 0xFF).coerceIn(keyLo, 127)
                        val atk = ((pBytes[ko + 12].toInt() and 0xFF) / 99f) * 2.0f
                        val dec = ((pBytes[ko + 13].toInt() and 0xFF) / 99f) * 4.0f
                        val sus = (pBytes[ko + 14].toInt() and 0xFF) / 99f
                        val rel = ((pBytes[ko + 15].toInt() and 0xFF) / 99f) * 3.0f

                        for (z in 0 until 4) {
                            val zo = ko + 34 + z * 24
                            if (zo + 24 > pBytes.size) break
                            val sName = decodeAkaiName(pBytes, zo, 12)
                            if (sName.isBlank()) continue
                            val sRef = sampleByVolumeAndName[
                                sampleKey(progRef.partitionOffset, progRef.volumeName, sName)
                            ] ?: sampleByName[sName.uppercase()] ?: continue
                            val sBytes = readFileChain(raf, sRef.partitionOffset, sRef.startBlock, sRef.lengthBytes)
                            val decoded = parseAkaiSample(sBytes, sName, sRef.isS3000) ?: continue
                            val sfSampleIdx = addSample(
                                decoded,
                                sampleKey(sRef.partitionOffset, sRef.volumeName, sRef.name) + "|" + sRef.startBlock
                            )

                            val velLo = (pBytes[zo + 12].toInt() and 0xFF).coerceIn(0, 127)
                            val velHi = (pBytes[zo + 13].toInt() and 0xFF).let { if (it <= 0) 127 else it.coerceIn(velLo, 127) }
                            val fine = pBytes[zo + 14].toInt().coerceIn(-50, 50)
                            val semi = pBytes[zo + 15].toInt().coerceIn(-36, 36)
                            val loudDb = pBytes[zo + 16].toInt().coerceIn(-48, 24)
                            val pan = (pBytes[zo + 18].toInt().coerceIn(-50, 50) * 10) // -500..500

                            ibags.add(Sf2Bag(igens.size, 0))
                            igens.add(Sf2Gen(43, 0, keyLo, keyHi))
                            igens.add(Sf2Gen(44, 0, velLo, velHi))
                            igens.add(Sf2Gen(58, decoded.root, 0, 0))
                            if (semi != 0) igens.add(Sf2Gen(51, semi, 0, 0))
                            if (fine != 0) igens.add(Sf2Gen(52, fine, 0, 0))
                            if (pan != 0) igens.add(Sf2Gen(17, pan, 0, 0))
                            if (loudDb < 0) igens.add(Sf2Gen(48, (-loudDb * 10).coerceIn(0, 1440), 0, 0))
                            if (atk > 0.01f) igens.add(Sf2Gen(34, (1200.0 * kotlin.math.log10(atk.toDouble()) / kotlin.math.log10(2.0)).roundToInt().coerceIn(-12000, 8000), 0, 0))
                            if (dec > 0.01f) igens.add(Sf2Gen(36, (1200.0 * kotlin.math.log10(dec.toDouble()) / kotlin.math.log10(2.0)).roundToInt().coerceIn(-12000, 8000), 0, 0))
                            igens.add(Sf2Gen(37, (-200.0 * kotlin.math.log10(sus.toDouble().coerceIn(0.01, 1.0))).roundToInt().coerceIn(0, 1000), 0, 0))
                            if (rel > 0.01f) igens.add(Sf2Gen(38, (1200.0 * kotlin.math.log10(rel.toDouble()) / kotlin.math.log10(2.0)).roundToInt().coerceIn(-12000, 8000), 0, 0))
                            igens.add(Sf2Gen(54, if (decoded.hasLoop) 1 else 0, 0, 0))
                            igens.add(Sf2Gen(53, sfSampleIdx, 0, 0))
                            addedZones++
                        }
                    }

                    if (addedZones > 0) {
                        val instIdx = instruments.size
                        instruments.add(Sf2Instrument(instIdx, progRef.name.take(19), instStartBag))
                        val pBagStart = pbags.size
                        pbags.add(Sf2Bag(pgens.size, 0))
                        pgens.add(Sf2Gen(41, instIdx, 0, 0))
                        val isDrum = progRef.name.contains("DRUM", true) || progRef.name.contains("KIT", true)
                        presets.add(
                            Sf2Preset(
                                index = presets.size,
                                name = progRef.name.take(19),
                                program = pIdx % 128,
                                bank = if (isDrum) 128 else (pIdx / 128),
                                bag = pBagStart
                            )
                        )
                    }
                }
            }

            // Fallback: if ISO only contains standalone samples (no programs matched), expose each sample as a preset
            if (presets.isEmpty() && index.samples.isNotEmpty()) {
                for ((si, sRef) in index.samples.withIndex()) {
                    if (isCancelled()) throw java.util.concurrent.CancellationException("ISO load cancelled")
                    val sBytes = readFileChain(raf, sRef.partitionOffset, sRef.startBlock, sRef.lengthBytes)
                    val decoded = parseAkaiSample(sBytes, sRef.name, sRef.isS3000) ?: continue
                    val sfSampleIdx = addSample(
                        decoded,
                        sampleKey(sRef.partitionOffset, sRef.volumeName, sRef.name) + "|" + sRef.startBlock
                    )
                    val instStartBag = ibags.size
                    ibags.add(Sf2Bag(igens.size, 0))
                    igens.add(Sf2Gen(43, 0, 0, 127))
                    igens.add(Sf2Gen(44, 0, 1, 127))
                    igens.add(Sf2Gen(58, decoded.root, 0, 0))
                    igens.add(Sf2Gen(54, if (decoded.hasLoop) 1 else 0, 0, 0))
                    igens.add(Sf2Gen(53, sfSampleIdx, 0, 0))

                    val instIdx = instruments.size
                    instruments.add(Sf2Instrument(instIdx, decoded.name.take(19), instStartBag))
                    val pBagStart = pbags.size
                    pbags.add(Sf2Bag(pgens.size, 0))
                    pgens.add(Sf2Gen(41, instIdx, 0, 0))
                    presets.add(Sf2Preset(presets.size, decoded.name.take(19), si % 128, si / 128, pBagStart))
                }
            }
        }

        if (presets.isEmpty()) {
            throw IllegalStateException("No se encontraron programas ni samples Akai legibles en la ISO.")
        }

        presets.add(Sf2Preset(presets.size, "EOP", 0, 0, pbags.size))
        pbags.add(Sf2Bag(pgens.size, 0))
        pgens.add(Sf2Gen(0, 0, 0, 0))
        instruments.add(Sf2Instrument(instruments.size, "EOI", ibags.size))
        ibags.add(Sf2Bag(igens.size, 0))
        igens.add(Sf2Gen(0, 0, 0, 0))
        sfSamples.add(Sf2Sample(sfSamples.size, "EOS", sampleCursor, sampleCursor, sampleCursor, sampleCursor, 44100, 60, 0, 0, 0))

        val smplBytes = smplOut.toByteArray()
        return Sf2Data(
            source = ByteArraySampleSource(smplBytes),
            fileName = displayName,
            smplOffset = 0L,
            smplSize = smplBytes.size.toLong(),
            presets = presets,
            pbags = pbags,
            pgens = pgens,
            instruments = instruments,
            ibags = ibags,
            igens = igens,
            samples = sfSamples
        )
    }
}
