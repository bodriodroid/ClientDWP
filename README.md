# ClientDWP v1.2

**ClientDWP** is an Android app (Kotlin, Jetpack Compose, Material 3) that converts **SoundFont 2 (`.sf2`)** files into **DirectWave (`.dwp`, `.dwb`)**, **SFZ + WAV**, and **WAV**, placing every instrument in its own folder inside the ZIP archive or target directory.

- **Version:** `1.2` (`versionCode = 3`)
- **License:** GNU GPL 3.0
- **Application ID:** `org.bodriodroid.clientdwp`

## Features / Características

- **Split instruments by Preset, SF2 Module, or GM/XG Module**: each SF2 submodule can be exported as its own separate instrument, or presets can be separated into GM/XG module folders.
- **Per-instrument folders**: Each instrument is exported in its own folder (`Strings/`, `Grand Piano/`, `Drum Kit/`, and `samples/` for SFZ).
- **Custom folder renaming**: Tap any preset row to override its output folder name.
- **Export formats**: DirectWave `.dwp` (embedded PCM float32), `.dwb` 16-channel bank, `SFZ + WAV`, and `WAV`.
- **Optimized Mode (low RAM / anti-lag)**:
  - Disk-streaming `.sf2` reader (`RandomAccessFile`) for multi-GB files without exhausting heap memory.
  - Bulk PCM block reads and 64 KB chunked streaming output for `.dwp` and `.wav`.
  - Uncompressed fast ZIP packaging for PCM audio (`Deflater.NO_COMPRESSION`).
  - Throttled progress updates and cancellation support during long conversions.
- **Built-in Audition & MIDI player**: Keyboard, drum pads, waveform/ADSR preview, and `.mid` playback.
- **DWP Inspector**: Inspect existing `.dwp` files and export WAV or SFZ+WAV in dedicated folders.
- **Languages**: Español, English, and Português (with a quick `ES / EN / PT` top-bar switcher).

## Build (GitHub Actions)

This repository includes a workflow at `.github/workflows/android-build.yml` that runs unit tests and builds the debug APK on every push to `main`/`master`, pull request, version tag (`v*`), or manual trigger (`workflow_dispatch`). The compiled APK is uploaded as the `ClientDWP-debug-apk` artifact (and attached to GitHub Releases when pushing a `v*` tag).

## License / Licencia

This project is licensed under the **GNU General Public License v3.0 (GPL-3.0)**.

- Official text (HTML): https://www.gnu.org/licenses/gpl-3.0.html
- Official text (plain text): https://www.gnu.org/licenses/gpl-3.0.txt

You are free to use, study, modify, and redistribute this software under the terms of the GPL-3.0 license. Any modified versions or derivative works distributed publicly must also be released under GPL-3.0 with their source code available. This software is provided as-is without warranty of any kind.
