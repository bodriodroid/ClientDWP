package com.example

import com.example.engine.ConversionOptions
import com.example.engine.DwpWriter
import com.example.engine.ExportFormat
import com.example.engine.ExportPlanner
import com.example.engine.FolderMode
import com.example.engine.Sf2Parser
import org.junit.Assert.assertEquals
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
}
