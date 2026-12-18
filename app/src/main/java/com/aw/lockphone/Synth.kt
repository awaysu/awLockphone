package com.aw.lockphone

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** 不用音效檔：開場就把幾個短音合成好，之後直接播。 */
class Synth {
    private val rate = 44100

    // 五聲音階（C 大調 C D E G A，兩個八度）—— 怎麼亂按都好聽
    private val freqs = doubleArrayOf(523.25, 587.33, 659.25, 783.99, 880.0, 1046.5, 1174.7, 1318.5, 1568.0, 1760.0)
    private val notes = freqs.map { makeTrack(tone(it, 0.35)) }
    private val pop = makeTrack(popSound())
    private var released = false

    val noteCount get() = notes.size

    fun note(i: Int) = play(notes[i.coerceIn(0, notes.size - 1)])
    fun pop() = play(pop)

    private fun play(t: AudioTrack) {
        if (released) return
        runCatching {
            if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.stop()
            t.reloadStaticData()
            t.play()
        }
    }

    fun release() {
        released = true
        (notes + pop).forEach { runCatching { it.release() } }
    }

    private fun tone(f: Double, sec: Double): ShortArray {
        val n = (rate * sec).toInt()
        return ShortArray(n) { i ->
            val t = i.toDouble() / rate
            val env = (if (t < 0.01) t / 0.01 else 1.0) * exp(-t * 9)
            // 加一點泛音，聽起來像鐘琴
            val v = sin(2 * PI * f * t) * 0.7 + sin(4 * PI * f * t) * 0.2 + sin(6 * PI * f * t) * 0.1
            (v * env * 0.45 * Short.MAX_VALUE).toInt().toShort()
        }
    }

    private fun popSound(): ShortArray {
        val n = (rate * 0.18).toInt()
        var phase = 0.0
        return ShortArray(n) { i ->
            val t = i.toDouble() / rate
            val f = 300 + 900 * exp(-t * 25)   // 往下滑的「啵」
            phase += 2 * PI * f / rate
            (sin(phase) * exp(-t * 22) * 0.5 * Short.MAX_VALUE).toInt().toShort()
        }
    }

    private fun makeTrack(pcm: ShortArray): AudioTrack {
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(pcm.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        t.write(pcm, 0, pcm.size)
        return t
    }
}
