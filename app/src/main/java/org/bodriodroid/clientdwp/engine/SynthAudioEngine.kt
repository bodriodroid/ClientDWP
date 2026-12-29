package org.bodriodroid.clientdwp.engine

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

data class WaveformPreview(
    val sampleName: String,
    val durationSec: Float,
    val rate: Int,
    val channels: Int,
    val root: Int,
    val loopMode: Int,
    val loopStartRatio: Float,
    val loopEndRatio: Float,
    val peaks: FloatArray // interleaved [min, max, min, max, ...]
)

class SynthAudioEngine {

    private companion object {
        const val OUTPUT_RATE = 44100
        const val CHANNELS = 2
        const val MAX_VOICES = 12
    }

    private class Voice(
        val pcm: ShortArray,
        val srcChannels: Int,
        val srcRate: Int,
        val srcFrames: Int,
        val step: Double,
        val hasLoop: Boolean,
        val loopStart: Double,
        val loopEnd: Double,
        val gainL: Float,
        val gainR: Float,
        val attackSec: Float,
        val decaySec: Float,
        val sustainLevel: Float,
        val releaseSec: Float,
        val maxDurationSec: Float
    ) {
        var pos: Double = 0.0
        var ageSec: Float = 0f
        var env: Float = 0f
        @Volatile var releasing: Boolean = false
        var releaseStartEnv: Float = 0f
        var releaseAgeSec: Float = 0f
        @Volatile var finished: Boolean = false
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val voices = CopyOnWriteArrayList<Voice>()
    private var audioTrack: AudioTrack? = null
    private var mixerJob: Job? = null
    private var midiJob: Job? = null
    private var sequenceJob: Job? = null

    @Volatile private var running = false
    @Volatile var masterVolume: Float = 0.8f

    @Synchronized
    private fun ensureMixerRunning() {
        if (running && mixerJob?.isActive == true) return
        running = true
        val minBuf = AudioTrack.getMinBufferSize(
            OUTPUT_RATE,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(OUTPUT_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: Exception) {
            running = false
            return
        }

        audioTrack = track
        try {
            track.play()
        } catch (_: Exception) {
            track.release()
            audioTrack = null
            running = false
            return
        }

        mixerJob = scope.launch {
            val frameCount = 512
            val mixL = FloatArray(frameCount)
            val mixR = FloatArray(frameCount)
            val outBuf = ShortArray(frameCount * CHANNELS)
            val dt = 1f / OUTPUT_RATE
            var idleFrames = 0

            while (isActive && running) {
                if (voices.isEmpty()) {
                    idleFrames += frameCount
                    if (idleFrames > OUTPUT_RATE * 2) {
                        // Spin down cleanly when idle
                        break
                    }
                    delay(12)
                    continue
                }
                idleFrames = 0
                mixL.fill(0f)
                mixR.fill(0f)

                val vol = masterVolume
                val toRemove = ArrayList<Voice>()

                for (v in voices) {
                    if (v.finished) {
                        toRemove.add(v)
                        continue
                    }
                    for (i in 0 until frameCount) {
                        if (v.finished) break

                        val idx = v.pos.toInt()
                        if (idx >= v.srcFrames - 1) {
                            if (v.hasLoop && v.loopEnd > v.loopStart + 1) {
                                v.pos = v.loopStart + ((v.pos - v.loopStart) % (v.loopEnd - v.loopStart))
                            } else {
                                v.finished = true
                                break
                            }
                        }

                        val i0 = v.pos.toInt().coerceIn(0, v.srcFrames - 1)
                        val i1 = if (v.hasLoop && i0 + 1 >= v.loopEnd.toInt()) {
                            v.loopStart.toInt().coerceIn(0, v.srcFrames - 1)
                        } else {
                            (i0 + 1).coerceIn(0, v.srcFrames - 1)
                        }
                        val frac = (v.pos - i0).toFloat()

                        val sL: Float
                        val sR: Float
                        if (v.srcChannels == 2) {
                            val l0 = v.pcm[i0 * 2] / 32768f
                            val l1 = v.pcm[i1 * 2] / 32768f
                            val r0 = v.pcm[i0 * 2 + 1] / 32768f
                            val r1 = v.pcm[i1 * 2 + 1] / 32768f
                            sL = l0 + (l1 - l0) * frac
                            sR = r0 + (r1 - r0) * frac
                        } else {
                            val m0 = v.pcm[i0] / 32768f
                            val m1 = v.pcm[i1] / 32768f
                            val m = m0 + (m1 - m0) * frac
                            sL = m
                            sR = m
                        }

                        // Envelope
                        val env = if (v.releasing) {
                            v.releaseAgeSec += dt
                            val rel = v.releaseSec.coerceAtLeast(0.01f)
                            val e = v.releaseStartEnv * (1f - v.releaseAgeSec / rel)
                            if (e <= 0.001f) {
                                v.finished = true
                                0f
                            } else e
                        } else {
                            v.ageSec += dt
                            if (v.ageSec > v.maxDurationSec) {
                                v.releasing = true
                                v.releaseStartEnv = v.env
                            }
                            if (v.ageSec < v.attackSec) {
                                (v.ageSec / v.attackSec.coerceAtLeast(0.001f)).coerceIn(0f, 1f)
                            } else {
                                val dAge = v.ageSec - v.attackSec
                                if (v.decaySec > 0.001f && dAge < v.decaySec) {
                                    1f - (1f - v.sustainLevel) * (dAge / v.decaySec)
                                } else {
                                    v.sustainLevel
                                }
                            }
                        }
                        v.env = env

                        mixL[i] += sL * env * v.gainL * vol
                        mixR[i] += sR * env * v.gainR * vol

                        v.pos += v.step
                        if (v.hasLoop && v.pos >= v.loopEnd) {
                            val span = v.loopEnd - v.loopStart
                            if (span > 1.0) v.pos -= span else v.finished = true
                        }
                    }
                    if (v.finished) toRemove.add(v)
                }

                if (toRemove.isNotEmpty()) voices.removeAll(toRemove.toSet())

                for (i in 0 until frameCount) {
                    val l = (mixL[i].coerceIn(-1f, 1f) * 30000f).roundToInt().toShort()
                    val r = (mixR[i].coerceIn(-1f, 1f) * 30000f).roundToInt().toShort()
                    outBuf[i * 2] = l
                    outBuf[i * 2 + 1] = r
                }
                try {
                    track.write(outBuf, 0, outBuf.size)
                } catch (_: Exception) {
                    break
                }
            }

            running = false
            try {
                track.stop()
                track.release()
            } catch (_: Exception) {
            }
            if (audioTrack === track) audioTrack = null
        }
    }

    fun triggerNote(
        sf: Sf2Data,
        zones: List<Sf2Zone>,
        midi: Int,
        velocity: Int,
        maxHoldSec: Float = 2.2f
    ): List<Sf2Zone> {
        val matching = zones.filter {
            midi in it.keyLow..it.keyHigh && velocity in it.velLow..it.velHigh
        }
        if (matching.isEmpty()) return emptyList()
        ensureMixerRunning()

        for (z in matching) {
            while (voices.size >= MAX_VOICES) {
                try {
                    if (voices.isNotEmpty()) voices.removeAt(0) else break
                } catch (_: IndexOutOfBoundsException) {
                    break
                }
            }
            val extracted = AudioProcessor.extractZonePcm(z, sf)
            if (extracted.frames <= 1) continue

            val pitchRatio = 2.0.pow((midi - z.root + z.coarse + z.fine / 100.0) / 12.0)
            val step = (extracted.rate.toDouble() / OUTPUT_RATE.toDouble()) * pitchRatio
            val attenLin = 10.0.pow(-z.attenDb / 20.0).toFloat()
            val velLin = 0.3f + 0.7f * (velocity.coerceIn(1, 127) / 127f)
            val amp = (attenLin * velLin * 0.55f).coerceIn(0f, 1.2f)
            val panPos = ((z.pan + 1f) * 0.5f).coerceIn(0f, 1f)
            val gainL = amp * (1f - panPos)
            val gainR = amp * panPos

            val hasLoop = z.loopMode == 1 || z.loopMode == 3
            val loopStart = ((z.left.loopStart.toLong() + z.loopStartOff.toLong()) - extracted.start.toLong())
                .toDouble().coerceIn(0.0, (extracted.frames - 2).coerceAtLeast(0).toDouble())
            val loopEnd = ((z.left.loopEnd.toLong() + z.loopEndOff.toLong()) - extracted.start.toLong())
                .toDouble().coerceIn(loopStart + 1.0, (extracted.frames - 1).coerceAtLeast(1).toDouble())

            val atk = if (z.attack >= 0f) z.attack.coerceIn(0.002f, 2f) else 0.004f
            val dec = if (z.decay >= 0f) z.decay.coerceIn(0.01f, 4f) else 0.12f
            val sus = if (z.sustain >= 0f) z.sustain.coerceIn(0.05f, 1f) else 0.85f
            val rel = if (z.release >= 0f) z.release.coerceIn(0.05f, 2.5f) else 0.25f

            voices.add(
                Voice(
                    pcm = extracted.pcm,
                    srcChannels = extracted.channels,
                    srcRate = extracted.rate,
                    srcFrames = extracted.frames,
                    step = step.coerceIn(0.05, 16.0),
                    hasLoop = hasLoop && loopEnd > loopStart + 4.0,
                    loopStart = loopStart,
                    loopEnd = loopEnd,
                    gainL = gainL,
                    gainR = gainR,
                    attackSec = atk,
                    decaySec = dec,
                    sustainLevel = sus,
                    releaseSec = rel,
                    maxDurationSec = if (hasLoop) maxHoldSec else (extracted.frames.toFloat() / extracted.rate) * 2f
                )
            )
        }
        return matching
    }

    fun playSequence(
        sf: Sf2Data,
        zones: List<Sf2Zone>,
        notes: List<Int>,
        stepMs: Long,
        velocity: Int,
        onNote: (Int, List<Sf2Zone>) -> Unit = { _, _ -> }
    ) {
        sequenceJob?.cancel()
        sequenceJob = scope.launch {
            for (n in notes) {
                if (!isActive) break
                val hit = triggerNote(sf, zones, n, velocity, maxHoldSec = (stepMs / 1000f) * 1.4f + 0.3f)
                onNote(n, hit)
                delay(stepMs)
            }
        }
    }

    fun playMidi(
        sf: Sf2Data,
        zones: List<Sf2Zone>,
        midi: MidiFileInfo,
        onFinished: () -> Unit,
        onNote: (Int, List<Sf2Zone>) -> Unit = { _, _ -> }
    ) {
        midiJob?.cancel()
        midiJob = scope.launch {
            val startWall = System.currentTimeMillis()
            for (event in midi.notes) {
                if (!isActive) break
                val targetMs = (event.timeSec * 1000.0).toLong()
                val elapsed = System.currentTimeMillis() - startWall
                val wait = targetMs - elapsed
                if (wait > 0) delay(wait)
                if (!isActive) break
                val hit = triggerNote(sf, zones, event.note, event.velocity, maxHoldSec = 0.8f)
                onNote(event.note, hit)
            }
            delay(1000)
            if (isActive) onFinished()
        }
    }

    fun stopMidi() {
        midiJob?.cancel()
        midiJob = null
        stopAll()
    }

    fun stopAll() {
        sequenceJob?.cancel()
        sequenceJob = null
        for (v in voices) {
            v.releaseStartEnv = v.env
            v.releasing = true
        }
    }

    @Synchronized
    fun release() {
        midiJob?.cancel()
        sequenceJob?.cancel()
        running = false
        mixerJob?.cancel()
        voices.clear()
        try {
            audioTrack?.stop()
            audioTrack?.release()
        } catch (_: Exception) {
        }
        audioTrack = null
    }

    fun buildWaveform(z: Sf2Zone, sf: Sf2Data, buckets: Int = 220): WaveformPreview {
        val extracted = AudioProcessor.extractZonePcm(z, sf)
        val frames = extracted.frames
        val ch = extracted.channels
        val peaks = FloatArray(buckets * 2)
        val step = (frames.toFloat() / buckets).coerceAtLeast(1f)
        for (x in 0 until buckets) {
            val startF = (x * step).toInt().coerceIn(0, (frames - 1).coerceAtLeast(0))
            val endF = min(frames, ((x + 1) * step).toInt().coerceAtLeast(startF + 1))
            var mn = 1f
            var mx = -1f
            val innerStep = ((endF - startF) / 64).coerceAtLeast(1)
            var i = startF
            while (i < endF) {
                val v = extracted.pcm[i * ch] / 32768f
                if (v < mn) mn = v
                if (v > mx) mx = v
                i += innerStep
            }
            if (mn > mx) { mn = 0f; mx = 0f }
            peaks[x * 2] = mn
            peaks[x * 2 + 1] = mx
        }
        val lsRatio = (((z.left.loopStart + z.loopStartOff) - extracted.start).toFloat() / frames.coerceAtLeast(1)).coerceIn(0f, 1f)
        val leRatio = (((z.left.loopEnd + z.loopEndOff) - extracted.start).toFloat() / frames.coerceAtLeast(1)).coerceIn(0f, 1f)
        return WaveformPreview(
            sampleName = z.left.name.ifBlank { "sample" },
            durationSec = frames.toFloat() / extracted.rate.coerceAtLeast(1),
            rate = extracted.rate,
            channels = extracted.channels,
            root = z.root,
            loopMode = z.loopMode,
            loopStartRatio = lsRatio,
            loopEndRatio = leRatio,
            peaks = peaks
        )
    }

    fun peakDb(peaks: FloatArray): Float {
        var maxA = 0f
        for (v in peaks) {
            val a = abs(v)
            if (a > maxA) maxA = a
        }
        return maxA
    }
}
