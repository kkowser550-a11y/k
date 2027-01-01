package com.kawsar.jarvis

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer

// Offline "hey / ok / hi Jarvis" detector using the openWakeWord models in assets/wake.
class WakeWord(private val context: Context) {
    private val env = OrtEnvironment.getEnvironment()
    private fun load(name: String) =
        env.createSession(context.assets.open("wake/$name").use { it.readBytes() })

    private val mel = load("melspectrogram.onnx")
    private val embed = load("embedding_model.onnx")
    private val word = load("hey_jarvis_v0.1.onnx")

    private var tail = FloatArray(480)
    private val mels = ArrayDeque<FloatArray>()
    private val features = ArrayDeque<FloatArray>()

    init { reset() }

    fun reset() {
        tail = FloatArray(480)
        mels.clear()
        repeat(76) { mels.addLast(FloatArray(32) { 1f }) }
        features.clear()
    }

    private fun run(session: OrtSession, data: FloatArray, vararg shape: Long): FloatArray =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape).use { input ->
            session.run(mapOf(session.inputNames.first() to input)).use { result ->
                val buffer = (result.get(0) as OnnxTensor).floatBuffer
                FloatArray(buffer.remaining()).also { buffer.get(it) }
            }
        }

    // chunk: exactly 1280 samples (80 ms at 16 kHz). Returns a score from 0 to 1.
    fun score(chunk: ShortArray): Float {
        val audio = FloatArray(1760)
        tail.copyInto(audio)
        for (i in chunk.indices) audio[480 + i] = chunk[i].toFloat()
        tail = audio.copyOfRange(1280, 1760)

        val spec = run(mel, audio, 1, 1760)
        for (f in 0 until spec.size / 32) mels.addLast(FloatArray(32) { spec[f * 32 + it] / 10f + 2f })
        while (mels.size > 76) mels.removeFirst()

        val window = FloatArray(76 * 32)
        mels.forEachIndexed { i, row -> row.copyInto(window, i * 32) }
        features.addLast(run(embed, window, 1, 76, 32, 1))
        while (features.size > 16) features.removeFirst()
        if (features.size < 16) return 0f

        val input = FloatArray(16 * 96)
        features.forEachIndexed { i, row -> row.copyInto(input, i * 96) }
        return run(word, input, 1, 16, 96)[0]
    }

    fun close() { mel.close(); embed.close(); word.close() }
}
