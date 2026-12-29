package org.bodriodroid.clientdwp.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Piano
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material.icons.outlined.ViewTimeline
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.bodriodroid.clientdwp.engine.MidiTables
import org.bodriodroid.clientdwp.engine.Sf2Zone
import org.bodriodroid.clientdwp.engine.WaveformPreview
import org.bodriodroid.clientdwp.ui.theme.LocalStudioColors
import org.bodriodroid.clientdwp.ui.theme.MonoFontFamily
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AuditionScreen(
    state: MainUiState,
    strings: UiStrings,
    onStepPreset: (Int) -> Unit,
    onPlayNote: (Int) -> Unit,
    onOctaveChange: (Int) -> Unit,
    onVelocityChange: (Int) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onStopAll: () -> Unit,
    onPlayScale: () -> Unit,
    onPlayChord: () -> Unit,
    onPlayArp: () -> Unit,
    onLoadMidi: () -> Unit,
    onPlayMidi: () -> Unit,
    onStopMidi: () -> Unit,
    modifier: Modifier = Modifier
) {
    val preset = state.activePreset
    if (state.sf2 == null || preset == null) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .padding(32.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Outlined.Piano,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(52.dp)
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = strings.auditionEmpty,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
        return
    }

    val studio = LocalStudioColors.current
    val firstZone = state.activeZones.firstOrNull()

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Active Preset Switcher Header (Prev / Next)
        item {
            StudioCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { onStepPreset(-1) },
                        enabled = state.presets.size > 1,
                        modifier = Modifier.testTag("prev_preset_btn")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
                            contentDescription = strings.prevPresetCd
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = state.activePresetName,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            TypeBadge(
                                text = if (state.activePresetIsDrum) strings.drumBadge else strings.melodicBadge,
                                isDrum = state.activePresetIsDrum
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        val minKey = state.activeZones.minOfOrNull { it.keyLow } ?: 0
                        val maxKey = state.activeZones.maxOfOrNull { it.keyHigh } ?: 127
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                Icons.Outlined.Folder,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = "${state.activePresetFolder}/ · B${preset.bank} P${preset.program} · ${state.activeZones.size}z · ${MidiTables.noteName(minKey)}–${MidiTables.noteName(maxKey)}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    IconButton(
                        onClick = { onStepPreset(1) },
                        enabled = state.presets.size > 1,
                        modifier = Modifier.testTag("next_preset_btn")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                            contentDescription = strings.nextPresetCd
                        )
                    }
                }
            }
        }

        // Zone Map Canvas with Live Last-Played Indicator
        item {
            StudioCard {
                SectionHeader(
                    icon = Icons.Outlined.ViewTimeline,
                    title = strings.zoneMapTitle,
                    trailing = {
                        state.lastPlayedMidi?.let { midi ->
                            Text(
                                text = "${MidiTables.noteName(midi)} [$midi]",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                )
                Spacer(Modifier.height(10.dp))
                ZoneMapCanvas(
                    zones = state.activeZones,
                    activeMidi = state.lastPlayedMidi,
                    consoleBg = studio.consoleBg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                )
            }
        }

        // Interactive Piano Keyboard with Note Labels & Key Highlights
        item {
            StudioCard {
                SectionHeader(
                    icon = Icons.Outlined.Piano,
                    title = strings.keyboardTitle,
                    trailing = {
                        Text(
                            text = "C${state.octave}–C${state.octave + 2}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                )
                Spacer(Modifier.height(10.dp))
                PianoKeyboardCanvas(
                    baseOctave = state.octave,
                    highlightedKeys = state.highlightedKeys,
                    onKeyPress = onPlayNote,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(144.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                        .testTag("piano_keyboard")
                )
                Spacer(Modifier.height(12.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilledTonalButton(onClick = onPlayScale, modifier = Modifier.testTag("play_scale_btn")) {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.scaleBtn)
                    }
                    FilledTonalButton(onClick = onPlayChord, modifier = Modifier.testTag("play_chord_btn")) {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.chordBtn)
                    }
                    FilledTonalButton(onClick = onPlayArp, modifier = Modifier.testTag("play_arp_btn")) {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.arpBtn)
                    }
                    OutlinedButton(onClick = onStopAll, modifier = Modifier.testTag("stop_audio_btn")) {
                        Icon(Icons.Outlined.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.stopAllBtn)
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("${strings.octaveLabel}: ${state.octave}", style = MaterialTheme.typography.labelMedium)
                Slider(
                    value = state.octave.toFloat(),
                    onValueChange = { onOctaveChange(it.roundToInt()) },
                    valueRange = 1f..7f,
                    steps = 5
                )
                Text("${strings.velocityLabel}: ${state.velocity}", style = MaterialTheme.typography.labelMedium)
                Slider(
                    value = state.velocity.toFloat(),
                    onValueChange = { onVelocityChange(it.roundToInt()) },
                    valueRange = 1f..127f
                )
                Text("${strings.volumeLabel}: ${(state.volume * 100).roundToInt()}%", style = MaterialTheme.typography.labelMedium)
                Slider(
                    value = state.volume,
                    onValueChange = onVolumeChange,
                    valueRange = 0f..1f
                )
            }
        }

        // Drum Pads (Bank 128)
        if (state.activePresetIsDrum) {
            item {
                val keys = remember(state.activeZones) {
                    state.activeZones.flatMap { z -> (z.keyLow..z.keyHigh).toList() }
                        .distinct()
                        .sorted()
                        .take(36)
                }
                StudioCard {
                    SectionHeader(
                        icon = Icons.Outlined.MusicNote,
                        title = strings.drumPadsTitle
                    )
                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        keys.forEach { k ->
                            val label = MidiTables.DRUM_NOTES[k] ?: MidiTables.noteName(k)
                            FilledTonalButton(onClick = { onPlayNote(k) }) {
                                Text("$k · $label", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }

        // Waveform Display + ADSR Readout
        item {
            StudioCard {
                SectionHeader(
                    icon = Icons.Outlined.GraphicEq,
                    title = strings.waveformTitle
                )
                Spacer(Modifier.height(10.dp))
                WaveformCanvas(
                    wave = state.waveform,
                    consoleBg = studio.consoleBg,
                    waveColor = MaterialTheme.colorScheme.primary,
                    loopColor = studio.loopHighlight,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(96.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                )
                state.waveform?.let { w ->
                    Spacer(Modifier.height(6.dp))
                    val loopText = when (w.loopMode) {
                        1 -> strings.loopContinuous
                        3 -> strings.loopSustain
                        else -> strings.loopNone
                    }
                    Text(
                        text = "${w.sampleName} · ${String.format(Locale.US, "%.2f", w.durationSec)}s · ${w.rate} Hz · " +
                            "${if (w.channels == 2) strings.stereoLabel else strings.monoLabel} · ${strings.rootLabel} ${MidiTables.noteName(w.root)} · $loopText",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (firstZone != null) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val atk = if (firstZone.attack >= 0f) "${(firstZone.attack * 1000).roundToInt()}ms" else "def"
                        val dec = if (firstZone.decay >= 0f) "${(firstZone.decay * 1000).roundToInt()}ms" else "def"
                        val sus = if (firstZone.sustain >= 0f) "${(firstZone.sustain * 100).roundToInt()}%" else "100%"
                        val rel = if (firstZone.release >= 0f) "${(firstZone.release * 1000).roundToInt()}ms" else "def"
                        AdsrChip("ATK", atk, Modifier.weight(1f))
                        AdsrChip("DEC", dec, Modifier.weight(1f))
                        AdsrChip("SUS", sus, Modifier.weight(1f))
                        AdsrChip("REL", rel, Modifier.weight(1f))
                    }
                }
            }
        }

        // MIDI File Tester
        item {
            StudioCard {
                SectionHeader(
                    icon = Icons.Outlined.MusicNote,
                    title = strings.midiTitle
                )
                Spacer(Modifier.height(8.dp))
                state.midiInfo?.let { m ->
                    Text(
                        text = "${m.fileName} · ${m.notes.size} ${strings.notesLabel} · ${String.format(Locale.US, "%.1f", m.durationSec)} s · SMF ${m.format}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.height(8.dp))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onLoadMidi, modifier = Modifier.testTag("load_midi_btn")) {
                        Icon(Icons.Outlined.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.midiLoadBtn)
                    }
                    Button(
                        onClick = onPlayMidi,
                        enabled = state.midiInfo != null && !state.midiPlaying,
                        modifier = Modifier.testTag("play_midi_btn")
                    ) {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.midiPlayBtn)
                    }
                    OutlinedButton(
                        onClick = onStopMidi,
                        enabled = state.midiPlaying,
                        modifier = Modifier.testTag("stop_midi_btn")
                    ) {
                        Icon(Icons.Outlined.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.midiStopBtn)
                    }
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun AdsrChip(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(
            modifier = Modifier.padding(vertical = 6.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                value,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun ZoneMapCanvas(
    zones: List<Sf2Zone>,
    activeMidi: Int?,
    consoleBg: Color,
    modifier: Modifier = Modifier
) {
    val blackSet = remember { setOf(1, 3, 6, 8, 10) }
    Canvas(modifier = modifier.background(consoleBg)) {
        val w = size.width
        val h = size.height
        val kw = w / 128f
        val pianoH = h * 0.28f

        for (k in 0 until 128) {
            val isBlack = (k % 12) in blackSet
            val isHit = activeMidi == k
            drawRect(
                color = when {
                    isHit -> Color(0xFFFF8C1A)
                    isBlack -> Color(0xFF1F242E)
                    else -> Color(0xFFDCE0E8)
                },
                topLeft = Offset(k * kw, h - pianoH),
                size = Size((kw - 0.5f).coerceAtLeast(1f), pianoH)
            )
        }

        val rows = zones.size.coerceIn(1, 10)
        val usableH = (h - pianoH - 12f).coerceAtLeast(20f)
        val rh = usableH / rows
        zones.take(200).forEachIndexed { i, z ->
            val y = 6f + (i % rows) * rh
            val hue = (28f + (i * 37) % 50)
            val lightness = (0.48f + ((i * 13) % 24) / 100f).coerceIn(0.4f, 0.72f)
            val barColor = Color.hsl(hue, 0.9f, lightness)
            val left = z.keyLow * kw
            val barW = ((z.keyHigh - z.keyLow + 1) * kw).coerceAtLeast(3f)
            drawRect(
                color = barColor,
                topLeft = Offset(left, y),
                size = Size(barW, (rh - 2.5f).coerceAtLeast(3f))
            )
        }

        if (activeMidi != null) {
            val x = activeMidi * kw + kw / 2f
            drawLine(
                color = Color(0xFFFFB35C),
                start = Offset(x, 0f),
                end = Offset(x, h),
                strokeWidth = 2.5f
            )
        }
    }
}

@Composable
private fun PianoKeyboardCanvas(
    baseOctave: Int,
    highlightedKeys: Set<Int>,
    onKeyPress: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val whiteSemis = remember { intArrayOf(0, 2, 4, 5, 7, 9, 11) }
    val hasBlackAfter = remember { setOf(0, 2, 5, 7, 9) }
    val baseMidi = (baseOctave + 1) * 12
    val labelPaint = remember {
        Paint().apply {
            isAntiAlias = true
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textSize = 24f
            color = android.graphics.Color.rgb(90, 96, 108)
        }
    }

    Canvas(
        modifier = modifier
            .background(Color(0xFF0A0C10))
            .pointerInput(baseMidi) {
                detectTapGestures { offset ->
                    val ww = size.width / 14f
                    val blackH = size.height * 0.60f
                    if (offset.y < blackH) {
                        for (i in 0 until 14) {
                            val semi = whiteSemis[i % 7]
                            if (semi in hasBlackAfter) {
                                val bx = (i + 1) * ww - ww * 0.32f
                                val bw = ww * 0.64f
                                if (offset.x in bx..(bx + bw)) {
                                    onKeyPress((baseMidi + (i / 7) * 12 + semi + 1).coerceIn(0, 127))
                                    return@detectTapGestures
                                }
                            }
                        }
                    }
                    val idx = (offset.x / ww).toInt().coerceIn(0, 13)
                    onKeyPress((baseMidi + (idx / 7) * 12 + whiteSemis[idx % 7]).coerceIn(0, 127))
                }
            }
    ) {
        val ww = size.width / 14f
        val h = size.height

        for (i in 0 until 14) {
            val midi = baseMidi + (i / 7) * 12 + whiteSemis[i % 7]
            val isPressed = highlightedKeys.contains(midi)
            drawRect(
                color = if (isPressed) Color(0xFFFFB35C) else Color(0xFFEDECE8),
                topLeft = Offset(i * ww + 1f, 0f),
                size = Size((ww - 2f).coerceAtLeast(1f), h)
            )
            // Note label at bottom of white key
            labelPaint.color = if (whiteSemis[i % 7] == 0) {
                android.graphics.Color.rgb(212, 107, 8)
            } else {
                android.graphics.Color.rgb(95, 102, 114)
            }
            labelPaint.textSize = (ww * 0.34f).coerceIn(16f, 26f)
            drawContext.canvas.nativeCanvas.drawText(
                MidiTables.noteName(midi),
                i * ww + ww / 2f,
                h - 14f,
                labelPaint
            )
        }
        val blackH = h * 0.60f
        for (i in 0 until 14) {
            val semi = whiteSemis[i % 7]
            if (semi in hasBlackAfter) {
                val midi = baseMidi + (i / 7) * 12 + semi + 1
                val isPressed = highlightedKeys.contains(midi)
                drawRect(
                    color = if (isPressed) Color(0xFFFF8C1A) else Color(0xFF161920),
                    topLeft = Offset((i + 1) * ww - ww * 0.32f, 0f),
                    size = Size(ww * 0.64f, blackH)
                )
                drawRect(
                    color = if (isPressed) Color(0xFFFFD099) else Color(0xFF2B313E),
                    topLeft = Offset((i + 1) * ww - ww * 0.32f, blackH - 6f),
                    size = Size(ww * 0.64f, 6f)
                )
            }
        }
    }
}

@Composable
private fun WaveformCanvas(
    wave: WaveformPreview?,
    consoleBg: Color,
    waveColor: Color,
    loopColor: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.background(consoleBg)) {
        val w = size.width
        val h = size.height
        val midY = h / 2f
        drawLine(Color(0xFF2F3644), Offset(0f, midY), Offset(w, midY), strokeWidth = 1f)
        if (wave == null || wave.peaks.isEmpty()) return@Canvas

        val buckets = wave.peaks.size / 2
        val dx = w / buckets.coerceAtLeast(1)
        for (i in 0 until buckets) {
            val mn = wave.peaks[i * 2]
            val mx = wave.peaks[i * 2 + 1]
            val x = i * dx + dx / 2f
            val y1 = midY - mx * (midY * 0.9f)
            val y2 = midY - mn * (midY * 0.9f)
            drawLine(waveColor, Offset(x, y1), Offset(x, y2), strokeWidth = dx.coerceAtLeast(1.5f))
        }
        if (wave.loopMode == 1 || wave.loopMode == 3) {
            val ls = wave.loopStartRatio * w
            val le = wave.loopEndRatio * w
            val lw = (le - ls).coerceAtLeast(2f)
            drawRect(
                color = loopColor.copy(alpha = 0.14f),
                topLeft = Offset(ls, 4f),
                size = Size(lw, h - 8f)
            )
            drawRect(
                color = loopColor,
                topLeft = Offset(ls, 4f),
                size = Size(lw, h - 8f),
                style = Stroke(width = 2f)
            )
        }
    }
}
