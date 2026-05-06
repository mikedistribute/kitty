package com.kitty.agent.core.voice.onnx

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.res.AssetManager
import java.nio.FloatBuffer

/**
 * Handles mel-spectrogram computation using ONNX model.
 */
internal class MelSpectrogram(
    private val assetManager: AssetManager,
    private val modelPath: String,
) : AutoCloseable {

    companion object {
        private const val BATCH_SIZE = 1
    }

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession = assetManager.open(modelPath).use { inputStream ->
        env.createSession(inputStream.readBytes())
    }
    
    /**
     * Compute mel-spectrogram from audio samples.
     * 
     * @param audioSamples Float array of audio samples
     * @return 2D array representing mel-spectrogram
     */
    fun computeMelSpectrogram(audioSamples: FloatArray): Array<FloatArray> {
        var inputTensor: OnnxTensor? = null
        
        return try {
            val floatBuffer = FloatBuffer.wrap(audioSamples)
            inputTensor = OnnxTensor.createTensor(
                env, 
                floatBuffer, 
                longArrayOf(BATCH_SIZE.toLong(), audioSamples.size.toLong())
            )
            
            session.run(mapOf(session.inputNames.first() to inputTensor)).use { results ->
                val outputTensor = results[0].value as Array<Array<Array<FloatArray>>>
                
                // Squeeze dimensions and apply transform
                val squeezed = squeeze(outputTensor)
                applyMelSpecTransform(squeezed)
            }
        } catch (e: Exception) {
            throw RuntimeException("Failed to compute mel-spectrogram", e)
        } finally {
            inputTensor?.close()
        }
    }
    
    private fun squeeze(originalArray: Array<Array<Array<FloatArray>>>): Array<FloatArray> {
        val squeezed = Array(originalArray[0][0].size) { i ->
            FloatArray(originalArray[0][0][0].size) { j ->
                originalArray[0][0][i][j]
            }
        }
        return squeezed
    }
    
    private fun applyMelSpecTransform(array: Array<FloatArray>): Array<FloatArray> {
        return Array(array.size) { i ->
            FloatArray(array[i].size) { j ->
                array[i][j] / 10.0f + 2.0f
            }
        }
    }
    
    override fun close() {
        session.close()
    }
}
