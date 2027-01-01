package dev.klio.dictor

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context

internal class Silero(context: Context, private val threshold: Float) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(1)
        options.setInterOpNumThreads(1)
        val model = context.assets.open("silero_vad.onnx").use { it.readBytes() }
        env.createSession(model, options)
    }
    private var state = Array(2) { Array(1) { FloatArray(128) } }
    private val audio = arrayOf(FloatArray(FRAME + 64))
    private val rate = OnnxTensor.createTensor(env, longArrayOf(RATE.toLong()))

    @Suppress("UNCHECKED_CAST")
    fun detects(pcm: ShortArray): Boolean {
        for (i in pcm.indices) audio[0][i + 64] = pcm[i] / 32768f
        val score = OnnxTensor.createTensor(env, audio).use { input ->
            OnnxTensor.createTensor(env, state).use { hidden ->
                session.run(mapOf("input" to input, "state" to hidden, "sr" to rate)).use { result ->
                    state = result.get(1).value as Array<Array<FloatArray>>
                    (result.get(0).value as Array<FloatArray>)[0][0]
                }
            }
        }
        audio[0].copyInto(audio[0], 0, FRAME, FRAME + 64)
        return score >= threshold
    }

    override fun close() {
        rate.close()
        session.close()
    }
}
