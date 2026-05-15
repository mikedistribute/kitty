package com.kitty.agent.core.voice

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.kitty.agent.core.voice.onnx.AudioProcessor
import com.kitty.agent.core.voice.onnx.AudioRecorder
import com.kitty.agent.core.voice.onnx.OnnxModelRunner
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * ONNX Runtime wake-word detector based on Re-MENTIA/openwakeword-android-kt.
 *
 * Pipeline:
 * AudioRecord 16 kHz PCM -> melspectrogram.onnx -> embedding_model.onnx
 * -> custom OpenWakeWord classifier -> wake callback.
 */
@Singleton
class OpenWakeWordOnnxWakeWordDetector @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val config: WakeWordConfig,
) : WakeWordDetector {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val running = AtomicBoolean(false)
    private val resourceLock = Any()

    private var job: Job? = null
    private var audioProcessor: AudioProcessor? = null
    private var modelRunner: OnnxModelRunner? = null
    private var lastDetectionAtMs = 0L

    override fun start(onWakeWord: () -> Unit) {
        if (!running.compareAndSet(false, true)) return

        val recorder: AudioRecorder
        val processor: AudioProcessor
        var pendingRunner: OnnxModelRunner? = null
        try {
            recorder = AudioRecorder(context)
            check(recorder.hasRecordPermission()) {
                "Microphone permission is required for OpenWakeWord."
            }

            val runner = OnnxModelRunner(context.assets, config.openWakeWordAssetPath)
            pendingRunner = runner
            processor = AudioProcessor(
                assetManager = context.assets,
                modelRunner = runner,
                melspectrogramAssetPath = config.melspectrogramAssetPath,
                embeddingAssetPath = config.embeddingAssetPath,
            )

            synchronized(resourceLock) {
                modelRunner = runner
                audioProcessor = processor
            }
        } catch (error: Throwable) {
            runCatching { pendingRunner?.close() }
            running.set(false)
            throw error
        }

        val detectorJob = scope.launch {
            var frameCount = 0
            try {
                Log.i(TAG, "Starting ONNX OpenWakeWord detector asset=${config.openWakeWordAssetPath}")
                recorder.startRecording().collect { audioBuffer ->
                    val score = processor.predictWakeWord(audioBuffer)
                    frameCount += 1
                    if (frameCount % SCORE_LOG_INTERVAL == 0) {
                        Log.d(TAG, "OpenWakeWord score=${"%.5f".format(score)} threshold=${config.threshold}")
                    }
                    if (score >= config.threshold && canEmitDetection()) {
                        lastDetectionAtMs = SystemClock.elapsedRealtime()
                        Log.i(TAG, "OpenWakeWord detected score=${"%.5f".format(score)}")
                        onWakeWord()
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                Log.e(TAG, "OpenWakeWord ONNX detector stopped with error.", error)
            } finally {
                closeResources(processor = processor, runner = pendingRunner)
                running.set(false)
            }
        }
        synchronized(resourceLock) {
            job = detectorJob
        }
    }

    override fun stop() {
        if (!running.getAndSet(false)) return
        val currentJob = job
        val currentProcessor = audioProcessor
        val currentRunner = modelRunner
        scope.launch {
            currentJob?.cancelAndJoin()
            closeResources(processor = currentProcessor, runner = currentRunner, stoppedJob = currentJob)
        }
    }

    override suspend fun stopAndJoin() {
        val currentJob = job
        if (!running.getAndSet(false) && currentJob == null) return
        val currentProcessor = audioProcessor
        val currentRunner = modelRunner
        currentJob?.cancelAndJoin()
        closeResources(processor = currentProcessor, runner = currentRunner, stoppedJob = currentJob)
    }

    private fun canEmitDetection(): Boolean {
        return SystemClock.elapsedRealtime() - lastDetectionAtMs >= config.debounceMs
    }

    private fun closeResources(
        processor: AudioProcessor?,
        runner: OnnxModelRunner?,
        stoppedJob: Job? = null,
    ) {
        synchronized(resourceLock) {
            if (audioProcessor === processor) audioProcessor = null
            if (modelRunner === runner) modelRunner = null
            if (stoppedJob == null || job === stoppedJob) job = null
        }
        runCatching { processor?.close() }
        runCatching { runner?.close() }
    }

    private companion object {
        private const val TAG = "Kitty.OpenWakeWord"
        private const val SCORE_LOG_INTERVAL = 20
    }
}
