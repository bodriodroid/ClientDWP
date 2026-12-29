# ClientDWP v1.0

**ClientDWP** is an Android app (Kotlin, Jetpack Compose, Material 3) that converts **SoundFont 2 (`.sf2`)** files to **FL Studio DirectWave (`.dwp`, `.dwb`)**, **SFZ + WAV**, and **WAV**, placing every instrument in its own folder inside the ZIP archive or target directory.

- **Version:** `1.0` (`versionCode = 1`)
- **License:** GNU GPL 3.0 (`https://www.gnu.org/licenses/gpl-3.0.html`)

## Features / Características

- **Per-instrument folders**: Each instrument gets its own folder (`Strings/`, `Grand Piano/`, `Drum Kit/`, and `samples/` for SFZ).
- **Custom folder renaming**: Tap any preset row to assign a custom output folder name.
- **Export formats**: DirectWave `.dwp` (embedded PCM float32), `.dwb` 16-channel bank, `SFZ + WAV`, and `WAV`.
- **Optimized Mode (low RAM / anti-lag)**:
  - Disk-streaming `.sf2` reader (`RandomAccessFile`) for multi-GB files without exhausting heap memory.
  - Bulk PCM block reads and 64 KB chunked streaming output for `.dwp` and `.wav`.
  - Uncompressed fast ZIP packaging for PCM audio (`Deflater.NO_COMPRESSION`).
  - Throttled progress updates and cancellation support during long conversions.
- **Built-in Audition & MIDI player**: Keyboard, drum pads, waveform/ADSR preview, and `.mid` playback.
- **DWP Inspector**: Inspect existing `.dwp` files and export WAV or SFZ+WAV in dedicated folders.
- **Languages**: Español, English, and Português (with a quick `ES / EN / PT` top-bar switcher).

## Notice / Aviso

- Not affiliated with **Image-Line** or the creators of **FL Studio**.
- Early/primitive development stage, based on the DWP/SF2 conversion approach from **ConvertWithMoss**.
- Very heavy `.sf2` files (e.g., ~3 GB Kontakt conversions) can consume significant device resources; keep **Optimized Mode** enabled and export in batches.

## Creator / Creador

**Bodriodroid**
- GitHub: https://github.com/bodriodroid
- ZGirlsLoader: https://github.com/bodriodroid/ZGIRLSLOADER
- Spanish Eaglercraft Patch: https://github.com/bodriodroid/Spanish_Eaglercraft_Patch

## License / Licencia

Released under the **GNU General Public License v3.0 (GPL-3.0)**.
Full official text: https://www.gnu.org/licenses/gpl-3.0.txt
