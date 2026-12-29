package org.bodriodroid.clientdwp.engine

object MidiTables {
    val NOTE_NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

    val GM_NAMES = arrayOf(
        "Acoustic Grand Piano", "Bright Acoustic Piano", "Electric Grand Piano", "Honky-tonk Piano",
        "Electric Piano 1", "Electric Piano 2", "Harpsichord", "Clavi",
        "Celesta", "Glockenspiel", "Music Box", "Vibraphone",
        "Marimba", "Xylophone", "Tubular Bells", "Dulcimer",
        "Drawbar Organ", "Percussive Organ", "Rock Organ", "Church Organ",
        "Reed Organ", "Accordion", "Harmonica", "Tango Accordion",
        "Acoustic Guitar (nylon)", "Acoustic Guitar (steel)", "Electric Guitar (jazz)", "Electric Guitar (clean)",
        "Electric Guitar (muted)", "Overdriven Guitar", "Distortion Guitar", "Guitar Harmonics",
        "Acoustic Bass", "Electric Bass (finger)", "Electric Bass (pick)", "Fretless Bass",
        "Slap Bass 1", "Slap Bass 2", "Synth Bass 1", "Synth Bass 2",
        "Violin", "Viola", "Cello", "Contrabass",
        "Tremolo Strings", "Pizzicato Strings", "Orchestral Harp", "Timpani",
        "String Ensemble 1", "String Ensemble 2", "Synth Strings 1", "Synth Strings 2",
        "Choir Aahs", "Voice Oohs", "Synth Voice", "Orchestra Hit",
        "Trumpet", "Trombone", "Tuba", "Muted Trumpet",
        "French Horn", "Brass Section", "Synth Brass 1", "Synth Brass 2",
        "Soprano Sax", "Alto Sax", "Tenor Sax", "Baritone Sax",
        "Oboe", "English Horn", "Bassoon", "Clarinet",
        "Piccolo", "Flute", "Recorder", "Pan Flute",
        "Blown Bottle", "Shakuhachi", "Whistle", "Ocarina",
        "Lead 1 (square)", "Lead 2 (sawtooth)", "Lead 3 (calliope)", "Lead 4 (chiff)",
        "Lead 5 (charang)", "Lead 6 (voice)", "Lead 7 (fifths)", "Lead 8 (bass + lead)",
        "Pad 1 (new age)", "Pad 2 (warm)", "Pad 3 (polysynth)", "Pad 4 (choir)",
        "Pad 5 (bowed)", "Pad 6 (metallic)", "Pad 7 (halo)", "Pad 8 (sweep)",
        "FX 1 (rain)", "FX 2 (soundtrack)", "FX 3 (crystal)", "FX 4 (atmosphere)",
        "FX 5 (brightness)", "FX 6 (goblins)", "FX 7 (echoes)", "FX 8 (sci-fi)",
        "Sitar", "Banjo", "Shamisen", "Koto",
        "Kalimba", "Bagpipe", "Fiddle", "Shanai",
        "Tinkle Bell", "Agogo", "Steel Drums", "Woodblock",
        "Taiko Drum", "Melodic Tom", "Synth Drum", "Reverse Cymbal",
        "Guitar Fret Noise", "Breath Noise", "Seashore", "Bird Tweet",
        "Telephone Ring", "Helicopter", "Applause", "Gunshot"
    )

    val DRUM_KITS: Map<Int, String> = mapOf(
        0 to "Standard Kit",
        1 to "Standard 2 Kit",
        2 to "Standard 3 Kit",
        8 to "Room Kit",
        9 to "Room 2 Kit",
        16 to "Power Kit",
        17 to "Rock Kit",
        24 to "Electronic Kit",
        25 to "TR-808 / Analog Kit",
        26 to "Analog 2 Kit",
        32 to "Jazz Kit",
        33 to "Jazz 2 Kit",
        40 to "Brush Kit",
        41 to "Brush 2 Kit",
        48 to "Orchestra Kit",
        49 to "Symphony Kit",
        56 to "SFX Kit",
        64 to "SFX 2 Kit",
        127 to "CM-64/32L Kit"
    )

    /** Detects GM/GS drum bank (128) as well as Yamaha XG drum/SFX kit banks (127/126). */
    fun isDrumPreset(bank: Int, name: String = ""): Boolean {
        if (bank == 128) return true
        if (bank == 127 || bank == 126) {
            val lower = name.lowercase()
            return lower.contains("kit") || lower.contains("drum") ||
                lower.contains("sfx") || lower.contains("perc") || lower.isBlank()
        }
        return false
    }

    fun bankLabel(bank: Int): String = when (bank) {
        0 -> "GM"
        126 -> "XG SFX"
        127 -> "XG Drum"
        128 -> "Drums"
        else -> "GS/XG"
    }

    val DRUM_NOTES: Map<Int, String> = mapOf(
        35 to "Acoustic Bass Drum", 36 to "Bass Drum 1", 37 to "Side Stick", 38 to "Acoustic Snare",
        39 to "Hand Clap", 40 to "Electric Snare", 41 to "Low Floor Tom", 42 to "Closed Hi-Hat",
        43 to "High Floor Tom", 44 to "Pedal Hi-Hat", 45 to "Low Tom", 46 to "Open Hi-Hat",
        47 to "Low-Mid Tom", 48 to "Hi-Mid Tom", 49 to "Crash Cymbal 1", 50 to "High Tom",
        51 to "Ride Cymbal 1", 52 to "Chinese Cymbal", 53 to "Ride Bell", 54 to "Tambourine",
        55 to "Splash Cymbal", 56 to "Cowbell", 57 to "Crash Cymbal 2", 58 to "Vibraslap",
        59 to "Ride Cymbal 2", 60 to "Hi Bongo", 61 to "Low Bongo", 62 to "Mute Hi Conga",
        63 to "Open Hi Conga", 64 to "Low Conga", 65 to "High Timbale", 66 to "Low Timbale",
        67 to "High Agogo", 68 to "Low Agogo", 69 to "Cabasa", 70 to "Maracas",
        71 to "Short Whistle", 72 to "Long Whistle", 73 to "Short Guiro", 74 to "Long Guiro",
        75 to "Claves", 76 to "Hi Wood Block", 77 to "Low Wood Block", 78 to "Mute Cuica",
        79 to "Open Cuica", 80 to "Mute Triangle", 81 to "Open Triangle"
    )

    fun noteName(midi: Int): String {
        val safe = midi.coerceIn(0, 127)
        return "${NOTE_NAMES[safe % 12]}${(safe / 12) - 1}"
    }

    fun gmName(program: Int): String = GM_NAMES.getOrElse(program) { "Preset $program" }

    fun gmCategory(bank: Int, program: Int, name: String = ""): String {
        if (isDrumPreset(bank, name)) return "Drums"
        return when (program) {
            in 0..7 -> "Piano"
            in 8..15 -> "Chromatic Percussion"
            in 16..23 -> "Organ"
            in 24..31 -> "Guitar"
            in 32..39 -> "Bass"
            in 40..47 -> "Strings"
            in 48..55 -> "Ensemble"
            in 56..63 -> "Brass"
            in 64..71 -> "Reed"
            in 72..79 -> "Pipe"
            in 80..87 -> "Synth Lead"
            in 88..95 -> "Synth Pad"
            in 96..103 -> "Synth FX"
            in 104..111 -> "Ethnic"
            in 112..119 -> "Percussive"
            in 120..127 -> "Sound FX"
            else -> "Other"
        }
    }
}
