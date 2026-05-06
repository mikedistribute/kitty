package com.kitty.agent.core.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max

/**
 * Local OpenWakeWord runtime.
 *
 * Pipeline:
 * 16 kHz PCM from AudioRecord -> melspectrogram.tflite -> embedding_model.tflite
 * -> hey_jarvis_v0.1.tflite -> confidence score.
 */
@Singleton
class OpenWakeWordTfliteWakeWordDetector @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val config: WakeWordConfig,
) : WakeWordDetector {
    private val running = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor()
    private var audioRecord: AudioRecord? = null
    private var melspecInterpreter: Interpreter? = null
    private var embeddingInterpreter: Interpreter? = null
    private var wakeInterpreter: Interpreter? = null
    private var lastDetectionAt = 0L

    @Synchronized
    override fun start(onWakeWord: () -> Unit) {
        if (running.get()) return
        check(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            "Microphone permission is required for OpenWakeWord."
        }
        running.set(true)
        executor.execute { runLoop(onWakeWord) }
    }

    @Synchronized
    override fun stop() {
        running.set(false)
        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null
        closeInterpreters()
    }

    private fun runLoop(onWakeWord: () -> Unit) {
        val featureBuffer = ArrayDeque<FloatArray>()
        val melspecBuffer = ArrayDeque<FloatArray>().apply {
            repeat(MELSPEC_WINDOW_FRAMES) { add(FloatArray(MEL_BINS) { 1f }) }
        }

        try {
            loadInterpreters()
            val recorder = createAudioRecord()
            audioRecord = recorder
            recorder.startRecording()

            val chunk = ShortArray(CHUNK_SAMPLES)
            while (running.get()) {
                val read = recorder.read(chunk, 0, chunk.size)
                if (read <= 0) continue

                val pcm = if (read == CHUNK_SAMPLES) chunk else chunk.copyOf(read)
                val melspecRows = runMelspectrogram(pcm)
                for (row in melspecRows) {
                    melspecBuffer.add(row)
                    while (melspecBuffer.size > MELSPEC_MAX_FRAMES) {
                        melspecBuffer.removeFirst()
                    }
                }

                val embeddingInput = latestMelspecWindow(melspecBuffer) ?: continue
                val embedding = runEmbedding(embeddingInput)
                featureBuffer.add(embedding)
                while (featureBuffer.size > FEATURE_BUFFER_FRAMES) {
                    featureBuffer.removeFirst()
                }

                if (featureBuffer.size < WAKE_FEATURE_FRAMES + WARMUP_FRAMES) continue

                val score = runWakeWord(featureBuffer.takeLast(WAKE_FEATURE_FRAMES))
                if (score >= config.threshold && canEmitDetection()) {
                    Log.i(TAG, "OpenWakeWord detected score=$score")
                    onWakeWord()
                }
            }
        } catch (error: Throwable) {
            Log.e(TAG, "OpenWakeWord detector stopped with error.", error)
        } finally {
            runCatching { audioRecord?.stop() }
            runCatching { audioRecord?.release() }
            audioRecord = null
            closeInterpreters()
            running.set(false)
        }
    }

    private fun loadInterpreters() {
        closeInterpreters()
        val options = Interpreter.Options().setNumThreads(1)
        melspecInterpreter = Interpreter(assetBuffer(config.melspectrogramAssetPath), options).apply {
            resizeInput(0, intArrayOf(1, CHUNK_SAMPLES), true)
            allocateTensors()
            Log.i(TAG, "melspec input=${getInputTensor(0).shape().contentToString()} output=${getOutputTensor(0).shape().contentToString()}")
        }
        embeddingInterpreter = Interpreter(assetBuffer(config.embeddingAssetPath), options).apply {
            resizeInput(0, intArrayOf(1, MELSPEC_WINDOW_FRAMES, MEL_BINS, 1), true)
            allocateTensors()
            Log.i(TAG, "embedding input=${getInputTensor(0).shape().contentToString()} output=${getOutputTensor(0).shape().contentToString()}")
        }
        wakeInterpreter = Interpreter(assetBuffer(config.openWakeWordAssetPath), options).apply {
            resizeInput(0, intArrayOf(1, WAKE_FEATURE_FRAMES, EMBEDDING_WIDTH), true)
            allocateTensors()
            Log.i(TAG, "wake input=${getInputTensor(0).shape().contentToString()} output=${getOutputTensor(0).shape().contentToString()}")
        }
    }

    private fun closeInterpreters() {
        runCatching { melspecInterpreter?.close() }
        runCatching { embeddingInterpreter?.close() }
        runCatching { wakeInterpreter?.close() }
        melspecInterpreter = null
        embeddingInterpreter = null
        wakeInterpreter = null
    }

    private fun createAudioRecord(): AudioRecord {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val bufferSize = max(minBuffer, CHUNK_SAMPLES * 8)
        return AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize,
        )
    }

    private fun runMelspectrogram(pcm: ShortArray): List<FloatArray> {
        val interpreter = checkNotNull(melspecInterpreter)
        val input = Array(1) { FloatArray(pcm.size) }
        for (i in pcm.indices) {
            input[0][i] = pcm[i].toFloat()
        }
        val outputShape = interpreter.getOutputTensor(0).shape()
        val output = newFloatOutput(outputShape)
        interpreter.run(input, output)
        val melBins = outputShape.lastOrNull() ?: MEL_BINS
        return flattenFloatOutput(output)
            .chunked(melBins)
            .map { row -> normalizeMelspecRow(row.toFloatArray()) }
            .filter { row -> row.isNotEmpty() }
        }

    private fun normalizeMelspecRow(row: FloatArray): FloatArray {
        return FloatArray(MEL_BINS) { index ->
            val raw = row.getOrElse(index) { 0f }
            raw / 10f + 2f
        }
    }

    private fun latestMelspecWindow(buffer: ArrayDeque<FloatArray>): Array<Array<Array<FloatArray>>>? {
        if (buffer.size < MELSPEC_WINDOW_FRAMES) return null
        val latest = buffer.takeLast(MELSPEC_WINDOW_FRAMES)
        return Array(1) {
            Array(MELSPEC_WINDOW_FRAMES) { frame ->
                Array(MEL_BINS) { bin ->
                    floatArrayOf(latest[frame][bin])
                }
            }
        }
    }

    private fun runEmbedding(input: Array<Array<Array<FloatArray>>>): FloatArray {
        val interpreter = checkNotNull(embeddingInterpreter)
        val outputShape = interpreter.getOutputTensor(0).shape()
        val output = newFloatOutput(outputShape)
        interpreter.run(input, output)
        val flattened = flattenFloatOutput(output)
        return FloatArray(EMBEDDING_WIDTH) { index ->
            flattened.getOrElse(index) { 0f }
        }
    }

    private fun runWakeWord(features: List<FloatArray>): Float {
        val interpreter = checkNotNull(wakeInterpreter)
        val input = Array(1) {
            Array(WAKE_FEATURE_FRAMES) { frame ->
                FloatArray(EMBEDDING_WIDTH) { dim ->
                    features[frame].getOrElse(dim) { 0f }
                }
            }
        }
        val output = newFloatOutput(interpreter.getOutputTensor(0).shape())
        interpreter.run(input, output)
        return flattenFloatOutput(output).firstOrNull() ?: 0f
    }

    private fun newFloatOutput(shape: IntArray): Any {
        return when (shape.size) {
            1 -> FloatArray(shape[0])
            2 -> Array(shape[0]) { FloatArray(shape[1]) }
            3 -> Array(shape[0]) { Array(shape[1]) { FloatArray(shape[2]) } }
            4 -> Array(shape[0]) { Array(shape[1]) { Array(shape[2]) { FloatArray(shape[3]) } } }
            else -> error("Unsupported TFLite output shape: ${shape.contentToString()}")
        }
    }

    private fun flattenFloatOutput(output: Any): List<Float> {
        return when (output) {
            is FloatArray -> output.toList()
            is Array<*> -> output.flatMap { child ->
                if (child == null) emptyList() else flattenFloatOutput(child)
            }
            else -> error("Unsupported TFLite output object: ${output::class.java.name}")
        }
    }

    private fun canEmitDetection(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastDetectionAt < config.debounceMs) return false
        lastDetectionAt = now
        return true
    }

    private fun assetBuffer(path: String): ByteBuffer {
        val bytes = context.assets.open(path).use { it.readBytes() }
        return ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply {
            put(bytes)
            rewind()
        }
    }

    private companion object {
        const val TAG = "Kitty.OpenWakeWord"
        const val SAMPLE_RATE = 16_000
        const val CHUNK_SAMPLES = 1_280
        const val MEL_BINS = 32
        const val MELSPEC_WINDOW_FRAMES = 76
        const val MELSPEC_MAX_FRAMES = 970
        const val EMBEDDING_WIDTH = 96
        const val FEATURE_BUFFER_FRAMES = 120
        const val WAKE_FEATURE_FRAMES = 16
        const val WARMUP_FRAMES = 5
    }
}
