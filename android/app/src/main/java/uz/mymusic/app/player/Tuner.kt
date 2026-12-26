package uz.mymusic.app.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.ByteBuffer
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/** `at` is in elapsed real time; null means the end of the current song. */
data class Sleep(val at: Long?)

/** Repeats from A to B; `to` is null while only A is chosen. */
data class Loop(val from: Long, val to: Long? = null)

/** What the screens and the service share: both live in one process. */
@Singleton
class Tuner @Inject constructor() {
    val sleep = MutableStateFlow<Sleep?>(null)
    val loop = MutableStateFlow<Loop?>(null)
}

private const val FADE = 3000f
private const val SLEEP_FADE = 10_000f

/** Songs fade in and out at their ends, and everything fades before the sleep timer stops it. */
fun volumeAt(position: Long, duration: Long, fade: Boolean, sleepIn: Long?): Float {
    var volume = 1f
    if (sleepIn != null) volume = minOf(volume, sleepIn / SLEEP_FADE)
    // The first step must be audible and very short pieces are left alone.
    if (fade && duration > 4 * FADE) volume = minOf(volume, (position + 150) / FADE, (duration - position) / FADE)
    return volume.coerceIn(0f, 1f)
}

val EqNames = listOf("Oddiy", "Bas", "Vokal", "Rok")
private val EqHz = listOf(60, 230, 910, 3600, 14000)
private val EqGains = listOf(listOf(0, 0, 0, 0, 0), listOf(600, 400, 0, 0, 100), listOf(-200, 0, 400, 400, 0), listOf(500, 200, -100, 200, 400))

/** Millibels for a frequency: phones have different bands, so the curve is interpolated. */
fun eqGain(preset: Int, hz: Int): Int {
    val gains = EqGains.getOrElse(preset) { EqGains[0] }
    val right = EqHz.indexOfFirst { it >= hz }
    if (right == 0) return gains.first()
    if (right < 0) return gains.last()
    val part = ln(hz.toDouble() / EqHz[right - 1]) / ln(EqHz[right].toDouble() / EqHz[right - 1])
    return (gains[right - 1] + (gains[right] - gains[right - 1]) * part).toInt()
}

/**
 * Brings quiet and loud songs to one level. It listens to a song from its start and settles within seconds.
 * shortcut: the first seconds of a song still carry the previous song's gain; measure files ahead if that is ever heard.
 */
@OptIn(UnstableApi::class)
class Leveler : BaseAudioProcessor() {
    @Volatile var enabled = false
    @Volatile private var fresh = true
    private var energy = 0.0
    private var samples = 0L
    private var peak = 0f
    private var gain = 1f

    fun newTrack() { fresh = true }

    // The player's sink turns everything into 16 bits before this.
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        val count = inputBuffer.remaining() / 2
        if (count == 0) return
        val output = replaceOutputBuffer(count * 2)
        if (!enabled && gain == 1f) {
            output.put(inputBuffer).flip()
            return
        }
        if (fresh) { fresh = false; energy = 0.0; samples = 0; peak = 0f }
        val start = inputBuffer.position()
        var sum = 0.0
        for (i in 0 until count) {
            val sample = inputBuffer.getShort(start + i * 2) / 32768f
            sum += sample * sample
            peak = maxOf(peak, abs(sample))
        }
        if (sqrt(sum / count) > SILENCE) { energy += sum; samples += count }
        var target = 1f
        if (enabled && samples > 0) target = (TARGET / sqrt(energy / samples)).toFloat().coerceIn(0.25f, 2.5f)
        val seconds = count.toFloat() / inputAudioFormat.channelCount / inputAudioFormat.sampleRate
        var next = gain + (target - gain) * minOf(1f, seconds)
        if (next > 1f && peak > 0f) next = next.coerceAtMost(maxOf(1f, 0.98f / peak)) // louder, but never distorted
        for (i in 0 until count) {
            val sample = inputBuffer.getShort(start + i * 2) * (gain + (next - gain) * i / count)
            output.putShort(sample.toInt().coerceIn(-32768, 32767).toShort())
        }
        gain = next
        inputBuffer.position(start + count * 2)
        output.flip()
    }

    private companion object {
        const val TARGET = 0.16
        const val SILENCE = 0.003
    }
}
