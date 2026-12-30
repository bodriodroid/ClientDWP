package org.bodriodroid.clientdwp

import org.bodriodroid.clientdwp.engine.AkaiIsoParser
import org.bodriodroid.clientdwp.engine.ByteArraySampleSource
import org.bodriodroid.clientdwp.engine.ConversionOptions
import org.bodriodroid.clientdwp.engine.DwpWriter
import org.bodriodroid.clientdwp.engine.ExportFormat
import org.bodriodroid.clientdwp.engine.ExportPlanner
import org.bodriodroid.clientdwp.engine.FolderMode
import org.bodriodroid.clientdwp.engine.LocalDirResolver
import org.bodriodroid.clientdwp.engine.MidiTables
import org.bodriodroid.clientdwp.engine.MultiFormatImporter
import org.bodriodroid.clientdwp.engine.NkiParser
import org.bodriodroid.clientdwp.engine.Sf2Bag
import org.bodriodroid.clientdwp.engine.Sf2Data
import org.bodriodroid.clientdwp.engine.Sf2Gen
import org.bodriodroid.clientdwp.engine.Sf2Instrument
import org.bodriodroid.clientdwp.engine.Sf2Parser
import org.bodriodroid.clientdwp.engine.Sf2Preset
import org.bodriodroid.clientdwp.engine.Sf2Sample
import org.bodriodroid.clientdwp.engine.Sf2Writer
import org.bodriodroid.clientdwp.engine.Sf3Decoder
import org.bodriodroid.clientdwp.engine.SfzParser
import org.bodriodroid.clientdwp.engine.SourceFormat
import org.bodriodroid.clientdwp.engine.SplitMode
import org.bodriodroid.clientdwp.engine.WavDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class Sf2EngineTest {

    @Test
    fun demoSf2_exportsSeparateFolderPerInstrumentInDwpZip() {
        val sf = Sf2Parser.makeDemoSf2()
        val presets = Sf2Parser.usablePresets(sf)
        assertEquals(6, presets.size)

        val selected = presets.map { it.index }.toSet()
        val opts = ConversionOptions(format = ExportFormat.DWP, mergeDrums = true)
        val out = ByteArrayOutputStream()

        val count = ExportPlanner.writeZip(out, sf, presets, selected, opts) { _, _, _ -> }
        assertTrue("Expected >= 4 files (3 melodic + 1 drum kit)", count >= 4)

        val entries = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                entries.add(e.name)
            }
        }

        // Verify dedicated instrument folders exist inside the ZIP
        assertTrue("Strings folder missing: $entries", entries.any { it == "Strings/" })
        assertTrue("Grand Piano folder missing: $entries", entries.any { it == "Grand Piano/" })
        assertTrue("Electric Bass folder missing: $entries", entries.any { it == "Electric Bass/" })
        assertTrue("Drum Kit folder missing: $entries", entries.any { it == "Drum Kit/" })

        // Verify .dwp lives inside its own folder
        assertTrue("Strings DWP inside Strings/: $entries", entries.any { it.startsWith("Strings/") && it.endsWith(".dwp") })
        assertTrue("Drum Kit DWP inside Drum Kit/: $entries", entries.any { it.startsWith("Drum Kit/") && it.endsWith(".dwp") })
    }

    @Test
    fun demoSf2_exportsSeparateFolderWithSamplesInSfzZip() {
        val sf = Sf2Parser.makeDemoSf2()
        val presets = Sf2Parser.usablePresets(sf)
        val selected = presets.map { it.index }.toSet()
        val opts = ConversionOptions(format = ExportFormat.SFZ, mergeDrums = true, includeReadme = false)
        val out = ByteArrayOutputStream()

        ExportPlanner.writeZip(out, sf, presets, selected, opts) { _, _, _ -> }

        val entries = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                entries.add(e.name)
            }
        }

        assertTrue("Strings SFZ missing: $entries", entries.any { it.startsWith("Strings/") && it.endsWith(".sfz") })
        assertTrue("Strings samples WAV missing: $entries", entries.any { it.startsWith("Strings/samples/") && it.endsWith(".wav") })
    }

    @Test
    fun dwpRoundTrip_writesValidMonolithicDwPrAndInspectsBack() {
        val sf = Sf2Parser.makeDemoSf2()
        val presets = Sf2Parser.usablePresets(sf)
        val stringsPreset = presets.first { it.name == "Strings" }
        val zones = Sf2Parser.zonesForPreset(sf, stringsPreset)
        assertTrue(zones.isNotEmpty())

        val dwp = DwpWriter.makeDwp("Strings", zones, sf, ConversionOptions())
        assertEquals("DwPr", String(dwp, 0, 4, Charsets.ISO_8859_1))

        val inspected = DwpWriter.inspectDwp(dwp, "Strings.dwp")
        assertEquals("Strings", inspected.instrumentName)
        assertEquals(1, inspected.zones.size)
        assertTrue("Expected non-empty PCM in inspected DWP", (inspected.zones.first().pcm?.size ?: 0) > 1000)
    }

    @Test
    fun dwbBank_hasValidDwBkHeader() {
        val sf = Sf2Parser.makeDemoSf2()
        val presets = Sf2Parser.usablePresets(sf)
        val entries = presets.take(3).map { it.name to Sf2Parser.zonesForPreset(sf, it) }
        val dwb = DwpWriter.makeDwb(entries, sf, ConversionOptions())
        assertEquals("DwBk", String(dwb, 0, 4, Charsets.ISO_8859_1))
    }

    @Test
    fun moduleFolderMode_usesSf2InstrumentModuleName() {
        val sf = Sf2Parser.makeDemoSf2()
        val stringsPreset = Sf2Parser.usablePresets(sf).first { it.name == "Strings" }
        val folder = ExportPlanner.folderForPreset(
            sf,
            stringsPreset,
            ConversionOptions(folderMode = FolderMode.PER_SF2_MODULE)
        )
        assertEquals("Strings", folder)
    }

    @Test
    fun customFolderOverride_placesPresetInRenamedFolderInZip() {
        val sf = Sf2Parser.makeDemoSf2()
        val presets = Sf2Parser.usablePresets(sf)
        val stringsPreset = presets.first { it.name == "Strings" }
        val opts = ConversionOptions(format = ExportFormat.DWP, includeReadme = false)
        val custom = mapOf(stringsPreset.index to "Mis Strings")
        val out = ByteArrayOutputStream()

        ExportPlanner.writeZip(out, sf, presets, setOf(stringsPreset.index), opts, customFolders = custom) { _, _, _ -> }

        val entries = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                entries.add(e.name)
            }
        }
        assertTrue("Custom folder missing: $entries", entries.any { it == "Mis Strings/" })
        assertTrue("DWP inside custom folder missing: $entries", entries.any { it.startsWith("Mis Strings/") && it.endsWith(".dwp") })

        val zones = Sf2Parser.zonesForPreset(sf, stringsPreset)
        assertTrue("Estimated bytes should be positive", ExportPlanner.estimateZonesBytes(zones, opts) > 0L)
    }

    @Test
    fun streamingDwpWithScratchFile_producesValidInspectableDwpAndGbFormatting() {
        assertEquals("3.00 GB", ExportPlanner.formatBytes(3L * 1024L * 1024L * 1024L))

        val sf = Sf2Parser.makeDemoSf2()
        val presets = Sf2Parser.usablePresets(sf)
        val stringsPreset = presets.first { it.name == "Strings" }
        val zones = Sf2Parser.zonesForPreset(sf, stringsPreset)
        val scratch = java.io.File.createTempFile("clientdwp_test_", ".dwp")
        val out = ByteArrayOutputStream()

        DwpWriter.writeDwpTo(
            dest = out,
            name = "Strings",
            zones = zones,
            sf = sf,
            options = ConversionOptions(fastMode = true),
            scratchFile = scratch
        )

        val dwp = out.toByteArray()
        assertEquals("DwPr", String(dwp, 0, 4, Charsets.ISO_8859_1))
        val inspected = DwpWriter.inspectDwp(dwp, "Strings.dwp")
        assertEquals("Strings", inspected.instrumentName)
        assertEquals(1, inspected.zones.size)
        assertTrue("Scratch file should be cleaned up", !scratch.exists())
    }

    @Test
    fun gmAndXgDrumKits_stayCountedSeparatelyEvenWithOver128PresetsAndMergeDrumsOn() {
        assertTrue(MidiTables.isDrumPreset(128, "Anything"))
        assertTrue(MidiTables.isDrumPreset(127, "XG Power Kit"))
        assertTrue(MidiTables.isDrumPreset(126, "SFX Kit"))
        assertFalse(MidiTables.isDrumPreset(0, "Grand Piano"))

        // 200 bytes = 100 PCM16 samples
        val sample = Sf2Sample(
            index = 0, name = "Tone", start = 0, end = 64,
            loopStart = 0, loopEnd = 64, rate = 44100,
            root = 60, corr = 0, link = 0, type = 1
        )
        val inst = Sf2Instrument(index = 0, name = "Inst", bag = 0)
        val ibags = listOf(Sf2Bag(gen = 0, mod = 0)) // no trailing EOI sentinel
        val igens = listOf(Sf2Gen(op = 53, amt = 0, lo = 0, hi = 0))

        // 128 melodic + 128:000 + 128:001 + 127:000 + 127:001 + 2 split hits at 128:008 = 134 presets
        val presets = mutableListOf<Sf2Preset>()
        val pbags = mutableListOf<Sf2Bag>()
        val pgens = mutableListOf<Sf2Gen>()

        fun addPreset(name: String, bank: Int, prog: Int) {
            val idx = presets.size
            presets.add(Sf2Preset(index = idx, name = name, program = prog, bank = bank, bag = pbags.size))
            pbags.add(Sf2Bag(gen = pgens.size, mod = 0))
            pgens.add(Sf2Gen(op = 41, amt = 0, lo = 0, hi = 0))
        }

        for (prog in 0 until 128) addPreset("Melodic $prog", bank = 0, prog = prog)
        addPreset("Standard Kit", bank = 128, prog = 0)
        addPreset("Standard 2 Kit", bank = 128, prog = 1)
        addPreset("XG Standard Kit", bank = 127, prog = 0)
        addPreset("XG Room Kit", bank = 127, prog = 1)
        addPreset("Room Kick", bank = 128, prog = 8)
        addPreset("Room Snare", bank = 128, prog = 8)

        val sf = Sf2Data(
            source = ByteArraySampleSource(ByteArray(256)),
            fileName = "GM_XG_Test.sf2",
            smplOffset = 0L,
            smplSize = 256L,
            presets = presets,
            pbags = pbags,
            pgens = pgens,
            instruments = listOf(inst),
            ibags = ibags,
            igens = igens,
            samples = listOf(sample)
        )

        val selected = presets.map { it.index }.toSet()
        val units = ExportPlanner.buildUnits(sf, presets, selected, ConversionOptions(mergeDrums = true))

        // 128 melodic + 4 distinct GM/XG kits + 1 merged 128:008 kit = 133 units
        assertEquals(133, units.size)
        val melodicUnits = units.filterIsInstance<ExportPlanner.ExportUnit.MelodicPreset>()
        assertTrue("128:000 missing", melodicUnits.any { it.preset.bank == 128 && it.preset.program == 0 && it.isDrum })
        assertTrue("128:001 missing", melodicUnits.any { it.preset.bank == 128 && it.preset.program == 1 && it.isDrum })
        assertTrue("127:000 missing", melodicUnits.any { it.preset.bank == 127 && it.preset.program == 0 && it.isDrum && it.displayName.contains("XG Standard Kit") })
        assertTrue("127:001 missing", melodicUnits.any { it.preset.bank == 127 && it.preset.program == 1 && it.isDrum && it.displayName.contains("XG Room Kit") })
        assertTrue("Merged 128:008 missing", units.any { it is ExportPlanner.ExportUnit.MergedDrums && it.fileBaseName.startsWith("128-008") })
    }

    @Test
    fun sfzExport_usesUsDecimalDotsInSpanishLocaleAndSkipsDegenerateLoop() {
        val sf = Sf2Parser.makeDemoSf2()
        val z = Sf2Parser.zonesForPreset(sf, Sf2Parser.usablePresets(sf).first()).first().copy(
            attenDb = 3.5f,
            attack = 0.125f,
            decay = 0.25f,
            sustain = 0.5f,
            release = 0.75f,
            loopMode = 1,
            loopStartOff = 100000,
            loopEndOff = -100000
        )
        val oldLocale = java.util.Locale.getDefault()
        val sfzText = try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("es-ES"))
            String(DwpWriter.makeSfzText("Test", listOf(z), sf, ConversionOptions(), listOf("a.wav")), Charsets.UTF_8)
        } finally {
            java.util.Locale.setDefault(oldLocale)
        }
        assertTrue("Expected dot decimal volume in SFZ: $sfzText", sfzText.contains("volume=-3.5"))
        assertTrue("Expected dot decimal attack in SFZ: $sfzText", sfzText.contains("ampeg_attack=0.125"))
        assertFalse("Degenerate loop should be omitted: $sfzText", sfzText.contains("loop_mode="))
    }

    @Test
    fun stereoPairing_centersPan_andToMonoOutputsSingleChannelDwp() {
        val frames = 1024
        val pcmBytes = ByteArray(frames * 2 * 2) // L (frames) + R (frames)
        val bb = java.nio.ByteBuffer.wrap(pcmBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        // Left silent except tail; Right loud near start -> tests stereo trimSilence preserves right audio
        bb.putShort(900 * 2, 12000)
        bb.putShort((frames + 100) * 2, 15000)

        val sL = Sf2Sample(0, "PianoL", 0, frames, 0, frames, 44100, 60, 0, link = 1, type = 2)
        val sR = Sf2Sample(1, "PianoR", frames, frames * 2, frames, frames * 2, 44100, 60, 0, link = 0, type = 4)
        val inst = Sf2Instrument(0, "StereoPiano", 0)
        val ibags = listOf(Sf2Bag(0, 0), Sf2Bag(4, 0), Sf2Bag(8, 0))
        val igens = listOf(
            // Left zone: pan -500, key 48..72
            Sf2Gen(43, 0, 48, 72), Sf2Gen(17, -500, 0, 0), Sf2Gen(52, 120, 0, 0), Sf2Gen(53, 0, 0, 0),
            // Right zone: pan +500, key 48..72
            Sf2Gen(43, 0, 48, 72), Sf2Gen(17, 500, 0, 0), Sf2Gen(52, 120, 0, 0), Sf2Gen(53, 1, 0, 0)
        )
        // Preset restricts key range to 60..80 -> intersection must be 60..72
        val preset = Sf2Preset(0, "Stereo", 0, 0, 0)
        val pbags = listOf(Sf2Bag(0, 0), Sf2Bag(2, 0))
        val pgens = listOf(Sf2Gen(43, 0, 60, 80), Sf2Gen(41, 0, 0, 0))

        val sf = Sf2Data(
            source = ByteArraySampleSource(pcmBytes),
            fileName = "stereo.sf2",
            smplOffset = 0L,
            smplSize = pcmBytes.size.toLong(),
            presets = listOf(preset),
            pbags = pbags,
            pgens = pgens,
            instruments = listOf(inst),
            ibags = ibags,
            igens = igens,
            samples = listOf(sL, sR)
        )

        assertEquals(1, Sf2Parser.usableInstrumentCount(sf))
        assertEquals(2, Sf2Parser.usableSampleCount(sf))

        val zones = Sf2Parser.zonesForPreset(sf, preset)
        assertEquals("L+R should merge into 1 stereo zone", 1, zones.size)
        val z = zones.first()
        assertEquals(60, z.keyLow)
        assertEquals(72, z.keyHigh)
        assertEquals(0f, z.pan, 0.001f)

        // Stereo trimSilence must keep Right channel audio starting at frame 100
        val (tStart, tEnd) = org.bodriodroid.clientdwp.engine.AudioProcessor.computeZoneBounds(z, sf, trimSilence = true)
        assertEquals(100, tStart)
        assertEquals(901, tEnd)

        // True mono DWP should emit 1 channel and fold +120 cents fine tune into root=59
        val monoDwp = DwpWriter.makeDwp("Stereo", listOf(z), sf, ConversionOptions(toMono = true))
        val inspected = DwpWriter.inspectDwp(monoDwp, "Stereo.dwp")
        assertEquals(1, inspected.zones.first().channels)
        assertEquals(59, inspected.zones.first().root)

        // Huge malformed startOff must clamp cleanly without throwing
        val badZone = z.copy(startOff = 999999)
        val (bStart, bEnd) = org.bodriodroid.clientdwp.engine.AudioProcessor.computeZoneBounds(badZone, sf, trimSilence = false)
        assertTrue(bStart in 0 until frames && bEnd in (bStart + 1)..frames)
    }

    private fun buildTestWavBytes(frames: Int = 512, rate: Int = 44100, channels: Int = 1): ByteArray {
        val dataSize = frames * channels * 2
        val bb = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray(Charsets.ISO_8859_1))
        bb.putInt(36 + dataSize)
        bb.put("WAVE".toByteArray(Charsets.ISO_8859_1))
        bb.put("fmt ".toByteArray(Charsets.ISO_8859_1))
        bb.putInt(16)
        bb.putShort(1) // PCM
        bb.putShort(channels.toShort())
        bb.putInt(rate)
        bb.putInt(rate * channels * 2)
        bb.putShort((channels * 2).toShort())
        bb.putShort(16)
        bb.put("data".toByteArray(Charsets.ISO_8859_1))
        bb.putInt(dataSize)
        for (i in 0 until frames) {
            val s = (kotlin.math.sin(i * 0.1) * 16000.0).toInt().toShort()
            for (c in 0 until channels) bb.putShort(s)
        }
        return bb.array()
    }

    @Test
    fun sf2Writer_roundTripProducesValidParseableSf2() {
        val demo = Sf2Parser.makeDemoSf2()
        val preset = Sf2Parser.usablePresets(demo).first { it.name == "Strings" }
        val zones = Sf2Parser.zonesForPreset(demo, preset)
        val sf2Bytes = Sf2Writer.buildSingleSf2("Strings", 0, 48, zones, demo, ConversionOptions())
        assertEquals("RIFF", String(sf2Bytes, 0, 4, Charsets.ISO_8859_1))
        assertEquals("sfbk", String(sf2Bytes, 8, 4, Charsets.ISO_8859_1))

        val tmp = File.createTempFile("rt_test_", ".sf2")
        try {
            tmp.writeBytes(sf2Bytes)
            Sf2Parser.parseFile(tmp, "Strings.sf2").use { reparsed ->
                val pList = Sf2Parser.usablePresets(reparsed)
                assertEquals(1, pList.size)
                assertEquals("Strings", pList.first().name)
                assertEquals(48, pList.first().program)
                assertTrue(Sf2Parser.zonesForPreset(reparsed, pList.first()).isNotEmpty())
            }
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun wavDecoder_andSfzParser_loadLocalDirIntoSf2AndExportDwp() {
        val dir = Files.createTempDirectory("sfz_test_").toFile()
        try {
            val samplesDir = File(dir, "samples").apply { mkdirs() }
            val wavBytes = buildTestWavBytes(frames = 600, rate = 44100, channels = 2)
            File(samplesDir, "lead.wav").writeBytes(wavBytes)

            val decoded = WavDecoder.decode(wavBytes)
            assertEquals(2, decoded.channels)
            assertEquals(600, decoded.frames)

            File(dir, "Lead.sfz").writeText(
                """
                <control>
                default_path=samples/
                <group>
                ampeg_attack=0.02
                ampeg_release=0.4
                <region>
                sample=lead.wav
                lokey=48 hikey=72 pitch_keycenter=c4
                loop_mode=loop_continuous loop_start=100 loop_end=500
                """.trimIndent(),
                Charsets.UTF_8
            )

            val resolver = LocalDirResolver(dir)
            val sf = SfzParser.loadSfzAsSf2("Lead.sfz", resolver, "Lead")
            val presets = Sf2Parser.usablePresets(sf)
            assertEquals(1, presets.size)
            val zones = Sf2Parser.zonesForPreset(sf, presets.first())
            assertEquals(1, zones.size)
            assertEquals(60, zones.first().root)
            assertEquals(48, zones.first().keyLow)
            assertEquals(72, zones.first().keyHigh)

            val dwp = DwpWriter.makeDwp("Lead", zones, sf, ConversionOptions())
            assertEquals("DwPr", String(dwp, 0, 4, Charsets.ISO_8859_1))
            assertEquals(2, DwpWriter.inspectDwp(dwp, "Lead.dwp").zones.first().channels)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sf3Decoder_withTestOggHook_decodesVorbisFlagAndRelativeLoops() {
        val demo = Sf2Parser.makeDemoSf2()
        val preset = Sf2Parser.usablePresets(demo).first()
        val zones = Sf2Parser.zonesForPreset(demo, preset)
        val rawSf2 = Sf2Writer.buildSingleSf2("OggTest", 0, 0, zones, demo, ConversionOptions())
        // Flip first sample's sfSampleType bit 0x10 and replace with fake Ogg marker in shdr
        val sf3File = File.createTempFile("sf3_test_", ".sf3")
        val tmpDir = Files.createTempDirectory("sf3_out_").toFile()
        try {
            // Locate "shdr" chunk inside rawSf2
            var shdrPos = -1
            for (i in 0 until rawSf2.size - 8) {
                if (rawSf2[i] == 's'.code.toByte() && rawSf2[i + 1] == 'h'.code.toByte() &&
                    rawSf2[i + 2] == 'd'.code.toByte() && rawSf2[i + 3] == 'r'.code.toByte()
                ) {
                    shdrPos = i + 8
                    break
                }
            }
            assertTrue("shdr chunk should exist", shdrPos > 0)
            val bb = ByteBuffer.wrap(rawSf2).order(ByteOrder.LITTLE_ENDIAN)
            // Rewrite sample 0 as Vorbis byte offsets 0..64 with relative loop 10..200
            bb.putInt(shdrPos + 20, 0)
            bb.putInt(shdrPos + 24, 64)
            bb.putInt(shdrPos + 28, 10)
            bb.putInt(shdrPos + 32, 200)
            bb.putShort(shdrPos + 44, (bb.getShort(shdrPos + 44).toInt() or 0x10).toShort())
            sf3File.writeBytes(rawSf2)

            assertTrue(Sf3Decoder.hasVorbisMagic(sf3File))
            val fakePcm = ShortArray(400) { (it * 20).toShort() }
            Sf3Decoder.testOggDecoder = { _, rate ->
                Sf3Decoder.DecodedOgg(fakePcm, rate, 1)
            }
            val decoded = Sf3Decoder.decodeSf3File(sf3File, "OggTest.sf3", tmpDir)
            decoded.use {
                assertFalse(Sf3Decoder.isSf3(it))
                val s0 = it.samples.first()
                assertEquals(400, s0.end - s0.start)
                assertEquals(s0.start + 10, s0.loopStart)
                assertEquals(s0.start + 200, s0.loopEnd)
            }
        } finally {
            Sf3Decoder.testOggDecoder = null
            sf3File.delete()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun nkiParser_readsZlibKontaktXml_andRejectsEncryptedHsinHeader() {
        val hsinHeader = ByteArray(128).also {
            "hsin_encrypted_kontakt_v7".toByteArray(Charsets.ISO_8859_1).copyInto(it)
        }
        val encDet = NkiParser.detect(hsinHeader)
        assertTrue(encDet is NkiParser.FormatDetection.UnsupportedModern)

        val dir = Files.createTempDirectory("nki_test_").toFile()
        try {
            File(dir, "piano.wav").writeBytes(buildTestWavBytes(frames = 400, rate = 44100, channels = 1))
            val xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <K4_Instrument name="OldPiano">
                    <Zone file="piano.wav" lowKey="36" highKey="84" rootKey="60" lowVelocity="1" highVelocity="127" />
                </K4_Instrument>
            """.trimIndent().toByteArray(Charsets.UTF_8)

            // Wrap XML after 16-byte header with zlib compression (Kontakt 1–4.1 style)
            val deflater = Deflater()
            deflater.setInput(xml)
            deflater.finish()
            val compOut = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                compOut.write(buf, 0, n)
            }
            deflater.end()
            val fakeNki = ByteArray(16) + compOut.toByteArray()

            val det = NkiParser.detect(fakeNki)
            assertTrue("Expected zlib XML to be readable", det is NkiParser.FormatDetection.ReadableXml)
            val sf = NkiParser.loadNkiAsSf2(fakeNki, "OldPiano.nki", LocalDirResolver(dir))
            assertEquals(1, Sf2Parser.usablePresets(sf).size)
            assertEquals(1, Sf2Parser.zonesForPreset(sf, Sf2Parser.usablePresets(sf).first()).size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun akaiIsoParser_indexesSyntheticPartitionAndConvertsProgramToSf2AndDwp() {
        val blockSize = AkaiIsoParser.BLOCK_SIZE
        val totalBlocks = 10
        val img = ByteArray(totalBlocks * blockSize)
        val bb = ByteBuffer.wrap(img).order(ByteOrder.LITTLE_ENDIAN)

        fun encodeAkaiName(name: String, dstOff: Int) {
            val padded = name.uppercase().padEnd(12, ' ').take(12)
            for (i in 0 until 12) {
                val c = padded[i]
                img[dstOff + i] = when (c) {
                    in '0'..'9' -> (c - '0').toByte()
                    ' ' -> 10
                    in 'A'..'Z' -> (11 + (c - 'A')).toByte()
                    else -> 10
                }
            }
        }

        // Partition header at block 0: size in blocks
        bb.putShort(0, totalBlocks.toShort())
        // Volume dir entry 0 at 0x00CA -> type=1, startBlock=1
        encodeAkaiName("VOL1", 0x00CA)
        bb.putShort(0x00CA + 12, 1)
        bb.putShort(0x00CA + 14, 1)

        // FAT EOF markers for blocks 1, 2, 3
        bb.putShort(0x070A + 1 * 2, 0x8000.toShort())
        bb.putShort(0x070A + 2 * 2, 0x8000.toShort())
        bb.putShort(0x070A + 3 * 2, 0x8000.toShort())

        // Volume directory at block 1: 2 entries (program in block 2, sample in block 3)
        val dirOff = 1 * blockSize
        encodeAkaiName("AKAI PIANO", dirOff)
        img[dirOff + 16] = 0x70.toByte() // S1000 program
        val progLen = 150 + 150
        img[dirOff + 17] = (progLen and 0xFF).toByte()
        img[dirOff + 18] = ((progLen shr 8) and 0xFF).toByte()
        img[dirOff + 19] = ((progLen shr 16) and 0xFF).toByte()
        bb.putShort(dirOff + 20, 2)

        val sampEntryOff = dirOff + 24
        encodeAkaiName("PIANO C3", sampEntryOff)
        img[sampEntryOff + 16] = 0x73.toByte() // S1000 sample
        val sampFrames = 500
        val sampLen = 150 + sampFrames * 2
        img[sampEntryOff + 17] = (sampLen and 0xFF).toByte()
        img[sampEntryOff + 18] = ((sampLen shr 8) and 0xFF).toByte()
        img[sampEntryOff + 19] = ((sampLen shr 16) and 0xFF).toByte()
        bb.putShort(sampEntryOff + 20, 3)

        // Program data at block 2 (150-byte header + 150-byte keygroup 0)
        val pOff = 2 * blockSize
        img[pOff + 42] = 1 // 1 keygroup
        val kgOff = pOff + 150
        img[kgOff + 3] = 24 // keyLow
        img[kgOff + 4] = 96 // keyHigh
        img[kgOff + 12] = 5 // atk
        img[kgOff + 14] = 80 // sus
        encodeAkaiName("PIANO C3", kgOff + 34)
        img[kgOff + 34 + 12] = 1
        img[kgOff + 34 + 13] = 127

        // Sample data at block 3 (150-byte header + PCM16)
        val sOff = 3 * blockSize
        img[sOff + 2] = 60 // root C4
        encodeAkaiName("PIANO C3", sOff + 3)
        bb.putInt(sOff + 26, sampFrames)
        bb.putInt(sOff + 30, 0)
        bb.putInt(sOff + 34, sampFrames)
        bb.putShort(sOff + 138, 44100.toShort())
        for (i in 0 until sampFrames) {
            bb.putShort(sOff + 150 + i * 2, (i * 15).toShort())
        }

        val isoFile = File.createTempFile("akai_test_", ".iso")
        try {
            isoFile.writeBytes(img)
            val idx = AkaiIsoParser.indexDisc(isoFile)
            assertEquals(1, idx.volumes.size)
            assertEquals(1, idx.programs.size)
            assertEquals(1, idx.samples.size)
            assertEquals("AKAI PIANO", idx.programs.first().name)

            val sf = AkaiIsoParser.loadProgramsAsSf2(isoFile, idx, setOf(0), "disc.iso")
            val presets = Sf2Parser.usablePresets(sf)
            assertEquals(1, presets.size)
            val zones = Sf2Parser.zonesForPreset(sf, presets.first())
            assertEquals(1, zones.size)
            val sf2Bytes = Sf2Writer.buildSingleSf2("AKAI PIANO", 0, 0, zones, sf, ConversionOptions())
            assertEquals("sfbk", String(sf2Bytes, 8, 4, Charsets.ISO_8859_1))
            val dwp = DwpWriter.makeDwp("AKAI PIANO", zones, sf, ConversionOptions())
            assertEquals("DwPr", String(dwp, 0, 4, Charsets.ISO_8859_1))
        } finally {
            isoFile.delete()
        }
    }

    @Test
    fun akaiIsoParser_readsMoreThan9PartitionsLongDirectoriesAndSameNameSamples() {
        val blockSize = AkaiIsoParser.BLOCK_SIZE

        fun encodeName(img: ByteArray, name: String, dstOff: Int) {
            val padded = name.uppercase().padEnd(12, ' ').take(12)
            for (i in 0 until 12) {
                val c = padded[i]
                img[dstOff + i] = when (c) {
                    in '0'..'9' -> (c - '0').toByte()
                    ' ' -> 10
                    in 'A'..'Z' -> (11 + (c - 'A')).toByte()
                    else -> 10
                }
            }
        }

        fun writeEntry(
            img: ByteArray, bb: ByteBuffer, off: Int, name: String,
            type: Int, len: Int, startBlock: Int
        ) {
            encodeName(img, name, off)
            img[off + 16] = type.toByte()
            img[off + 17] = (len and 0xFF).toByte()
            img[off + 18] = ((len shr 8) and 0xFF).toByte()
            img[off + 19] = ((len shr 16) and 0xFF).toByte()
            bb.putShort(off + 20, startBlock.toShort())
        }

        fun writeProgramAndSample(
            img: ByteArray, bb: ByteBuffer, progBlockOff: Int, sampBlockOff: Int, sampFrames: Int
        ) {
            img[progBlockOff + 42] = 1 // 1 keygroup
            val kgOff = progBlockOff + 150
            img[kgOff + 3] = 24
            img[kgOff + 4] = 96
            img[kgOff + 14] = 80
            encodeName(img, "PIANO C3", kgOff + 34)
            img[kgOff + 34 + 12] = 1
            img[kgOff + 34 + 13] = 127

            img[sampBlockOff + 2] = 60
            encodeName(img, "PIANO C3", sampBlockOff + 3)
            bb.putInt(sampBlockOff + 26, sampFrames)
            bb.putInt(sampBlockOff + 30, 0)
            bb.putInt(sampBlockOff + 34, sampFrames)
            bb.putShort(sampBlockOff + 138, 44100.toShort())
            for (i in 0 until sampFrames) bb.putShort(sampBlockOff + 150 + i * 2, (i * 10).toShort())
        }

        // 12 partitions x 4 blocks, same program/sample names in every partition
        // but a different sample length in each one.
        val partitions = 12
        val blocksPerPartition = 4
        val img = ByteArray(partitions * blocksPerPartition * blockSize)
        val bb = ByteBuffer.wrap(img).order(ByteOrder.LITTLE_ENDIAN)
        val expectedFrames = mutableListOf<Int>()
        for (p in 0 until partitions) {
            val base = p * blocksPerPartition * blockSize
            bb.putShort(base, blocksPerPartition.toShort())
            encodeName(img, "VOL$p", base + 0x00CA)
            bb.putShort(base + 0x00CA + 12, 1)
            bb.putShort(base + 0x00CA + 14, 1)
            for (b in 1..3) bb.putShort(base + 0x070A + b * 2, 0x8000.toShort())

            val sampFrames = 100 + p * 10
            expectedFrames.add(sampFrames)
            val dirOff = base + blockSize
            writeEntry(img, bb, dirOff, "AKAI PIANO", 0x70, 300, 2)
            writeEntry(img, bb, dirOff + 24, "PIANO C3", 0x73, 150 + sampFrames * 2, 3)
            writeProgramAndSample(img, bb, base + 2 * blockSize, base + 3 * blockSize, sampFrames)
        }

        val isoFile = File.createTempFile("akai_many_partitions_", ".iso")
        try {
            isoFile.writeBytes(img)
            val idx = AkaiIsoParser.indexDisc(isoFile)
            assertEquals(partitions, idx.partitionCount)
            assertEquals(partitions, idx.programs.size)
            assertEquals(partitions, idx.samples.size)

            val sf = AkaiIsoParser.loadProgramsAsSf2(isoFile, idx, null, "disc.iso")
            assertEquals(partitions, Sf2Parser.usablePresets(sf).size)
            // Same-name samples from different partitions must not collapse into one.
            val lengths = sf.samples.dropLast(1).map { it.end - it.start }
            assertEquals(expectedFrames, lengths)
        } finally {
            isoFile.delete()
        }

        // One volume whose directory spans 3 blocks with the program entry
        // past the old 2-block (~682 entry) cutoff.
        val totalBlocks = 6
        val img2 = ByteArray(totalBlocks * blockSize)
        val bb2 = ByteBuffer.wrap(img2).order(ByteOrder.LITTLE_ENDIAN)
        bb2.putShort(0, totalBlocks.toShort())
        encodeName(img2, "BIGVOL", 0x00CA)
        bb2.putShort(0x00CA + 12, 1)
        bb2.putShort(0x00CA + 14, 1)
        bb2.putShort(0x070A + 1 * 2, 2) // dir chain 1 -> 2 -> 3
        bb2.putShort(0x070A + 2 * 2, 3)
        bb2.putShort(0x070A + 3 * 2, 0x8000.toShort())
        bb2.putShort(0x070A + 4 * 2, 0x8000.toShort())
        bb2.putShort(0x070A + 5 * 2, 0x8000.toShort())

        // Directory entries are a seamless stream across the chained blocks.
        val dirStream = ByteArray(3 * blockSize)
        val dirBb = ByteBuffer.wrap(dirStream).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 700) writeEntry(dirStream, dirBb, i * 24, "DUMMY", 0x73, 200, 5)
        writeEntry(dirStream, dirBb, 700 * 24, "AKAI PIANO", 0x70, 300, 4)
        writeEntry(dirStream, dirBb, 701 * 24, "PIANO C3", 0x73, 150 + 500 * 2, 5)
        dirStream.copyInto(img2, blockSize)
        writeProgramAndSample(img2, bb2, 4 * blockSize, 5 * blockSize, 500)

        val isoFile2 = File.createTempFile("akai_big_dir_", ".iso")
        try {
            isoFile2.writeBytes(img2)
            val idx2 = AkaiIsoParser.indexDisc(isoFile2)
            assertEquals(1, idx2.programs.size)
            assertEquals(701, idx2.samples.size)
            val sf2 = AkaiIsoParser.loadProgramsAsSf2(isoFile2, idx2, setOf(0), "disc.iso")
            assertEquals(1, Sf2Parser.usablePresets(sf2).size)
        } finally {
            isoFile2.delete()
        }
    }

    @Test
    fun splitModes_separateSf2SubmodulesAndGmXgModuleFolders() {
        val demo = Sf2Parser.makeDemoSf2()
        val preset = Sf2Parser.usablePresets(demo).first { it.name == "Strings" }
        val baseZone = Sf2Parser.zonesForPreset(demo, preset).first()
        val zones = listOf(
            baseZone.copy(moduleName = "Violin Section"),
            baseZone.copy(moduleName = "Violin Section"),
            baseZone.copy(moduleName = "Cello Section")
        )
        val cache = mapOf(preset.index to zones)

        // SF2 Module: each submodule becomes a separate instrument.
        val moduleUnits = ExportPlanner.buildUnits(
            demo, listOf(preset), setOf(preset.index),
            ConversionOptions(splitMode = SplitMode.SF2_MODULE), cache
        )
        assertEquals(2, moduleUnits.size)
        assertEquals(listOf("Violin Section", "Cello Section"), moduleUnits.map { it.displayName })
        assertEquals(listOf(2, 1), moduleUnits.map { it.zones.size })
        assertEquals("Violin Section", moduleUnits.first().folderName)

        // GM/XG Module: one instrument, separated into bank/category folders.
        val gmUnits = ExportPlanner.buildUnits(
            demo, listOf(preset), setOf(preset.index),
            ConversionOptions(splitMode = SplitMode.GM_XG_MODULE), cache
        )
        assertEquals(1, gmUnits.size)
        assertEquals("GM/Ensemble", gmUnits.first().folderName)
        assertEquals(3, gmUnits.first().zones.size)

        // Preset mode keeps the classic single instrument.
        val presetUnits = ExportPlanner.buildUnits(
            demo, listOf(preset), setOf(preset.index),
            ConversionOptions(splitMode = SplitMode.PRESET), cache
        )
        assertEquals(1, presetUnits.size)
        assertEquals("Strings", presetUnits.first().displayName)
    }

    @Test
    fun multiFormatImporter_scansZipAndBatchConvertsSelectedEntries() {
        val demo = Sf2Parser.makeDemoSf2()
        val presets = Sf2Parser.usablePresets(demo)
        val p1 = presets.first { it.name == "Strings" }
        val p2 = presets.first { it.name == "Grand Piano" }
        val sf2A = Sf2Writer.buildSingleSf2("Strings", 0, 48, Sf2Parser.zonesForPreset(demo, p1), demo, ConversionOptions())
        val sf2B = Sf2Writer.buildSingleSf2("Grand Piano", 0, 0, Sf2Parser.zonesForPreset(demo, p2), demo, ConversionOptions())

        val packZip = File.createTempFile("pack_test_", ".zip")
        val tmpDir = Files.createTempDirectory("batch_tmp_").toFile()
        try {
            ZipOutputStream(packZip.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("Strings/Strings.sf2"))
                zos.write(sf2A)
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("Pianos/Grand.sf2"))
                zos.write(sf2B)
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("__MACOSX/._ignore.sf2"))
                zos.write(byteArrayOf(1, 2, 3))
                zos.closeEntry()
            }

            val items = MultiFormatImporter.scanZip(packZip)
            assertEquals(2, items.size)
            assertTrue(items.all { it.format == SourceFormat.SF2 })

            val outZip = ByteArrayOutputStream()
            val exportedCount = MultiFormatImporter.batchConvertToZip(
                outputStream = outZip,
                items = items,
                loader = { item -> MultiFormatImporter.loadItemFromZip(packZip, item, tmpDir) },
                options = ConversionOptions(format = ExportFormat.DWP),
                tempDir = tmpDir
            ) { _, _, _ -> }
            assertEquals(2, exportedCount)

            val entries = mutableListOf<String>()
            ZipInputStream(ByteArrayInputStream(outZip.toByteArray())).use { zis ->
                while (true) {
                    val e = zis.nextEntry ?: break
                    entries.add(e.name)
                }
            }
            assertTrue("Expected Strings pack DWP in $entries", entries.any { it.startsWith("Strings/") && it.endsWith(".dwp") })
            assertTrue("Expected Grand pack DWP in $entries", entries.any { it.startsWith("Grand/") && it.endsWith(".dwp") })
        } finally {
            packZip.delete()
            tmpDir.deleteRecursively()
        }
    }
}
