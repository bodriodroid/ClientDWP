package com.example

import com.example.engine.ByteArraySampleSource
import com.example.engine.ConversionOptions
import com.example.engine.DwpWriter
import com.example.engine.ExportFormat
import com.example.engine.ExportPlanner
import com.example.engine.FolderMode
import com.example.engine.MidiTables
import com.example.engine.Sf2Bag
import com.example.engine.Sf2Data
import com.example.engine.Sf2Gen
import com.example.engine.Sf2Instrument
import com.example.engine.Sf2Parser
import com.example.engine.Sf2Preset
import com.example.engine.Sf2Sample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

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
            java.util.Locale.setDefault(java.util.Locale("es", "ES"))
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
        val (tStart, tEnd) = com.example.engine.AudioProcessor.computeZoneBounds(z, sf, trimSilence = true)
        assertEquals(100, tStart)
        assertEquals(901, tEnd)

        // True mono DWP should emit 1 channel and fold +120 cents fine tune into root=59
        val monoDwp = DwpWriter.makeDwp("Stereo", listOf(z), sf, ConversionOptions(toMono = true))
        val inspected = DwpWriter.inspectDwp(monoDwp, "Stereo.dwp")
        assertEquals(1, inspected.zones.first().channels)
        assertEquals(59, inspected.zones.first().root)

        // Huge malformed startOff must clamp cleanly without throwing
        val badZone = z.copy(startOff = 999999)
        val (bStart, bEnd) = com.example.engine.AudioProcessor.computeZoneBounds(badZone, sf, trimSilence = false)
        assertTrue(bStart in 0 until frames && bEnd in (bStart + 1)..frames)
    }
}
