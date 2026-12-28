package com.retrosnes.emulator.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.util.Log
import com.retrosnes.emulator.core.NativeCoreBridge
import java.util.concurrent.atomic.AtomicBoolean

class AudioDriver {

    companion object {
        const val TAG = "AudioDriver"
        const val DEFAULT_SAMPLE_RATE = 32000
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_OUT_STEREO
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
    }

    private var audioTrack: AudioTrack? = null
    private val trackLock = Any()
    private var playbackThread: Thread? = null
    private val isRunning = AtomicBoolean(false)
    private val isPaused = AtomicBoolean(false)
    private val pauseLock = Object()
    private var currentSampleRate = DEFAULT_SAMPLE_RATE
    private var currentVolume = 1.0f
    var isRemotePlaybackMode: Boolean = false
    var onAudioChunkPulled: ((ShortArray, Int) -> Unit)? = null

    fun writeRemoteSamples(samples: ShortArray) {
        if (!isRunning.get()) return
        synchronized(trackLock) {
            try {
                val track = audioTrack
                if (track != null) {
                    if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                        track.play()
                    }
                    val written = track.write(samples, 0, samples.size)
                    if (written < 0) {
                        recreateAudioTrack()
                    }
                }
            } catch (_: Exception) {}
        }
    }

    fun setVolume(volume: Float) {
        currentVolume = volume.coerceIn(0.0f, 1.0f)
        synchronized(trackLock) {
            try {
                audioTrack?.setVolume(currentVolume)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun getVolume(): Float = currentVolume

    fun pause() {
        isPaused.set(true)
        synchronized(trackLock) {
            try {
                audioTrack?.pause()
                audioTrack?.flush()
            } catch (_: Exception) {}
        }
    }

    fun resume() {
        isPaused.set(false)
        synchronized(pauseLock) {
            pauseLock.notifyAll()
        }
        synchronized(trackLock) {
            try {
                if (isRunning.get() && audioTrack?.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    audioTrack?.play()
                }
            } catch (_: Exception) {}
        }
    }

    fun restart(sampleRate: Int = DEFAULT_SAMPLE_RATE) {
        val targetRate = if (sampleRate in 8000..192000) sampleRate else DEFAULT_SAMPLE_RATE
        if (isRunning.get() && currentSampleRate == targetRate && audioTrack?.playState == AudioTrack.PLAYSTATE_PLAYING) {
            isPaused.set(false)
            return
        }
        stop()
        currentSampleRate = 0
        start(targetRate)
    }

    private fun createAudioTrackInstance(rate: Int): AudioTrack? {
        val minBufferSize = AudioTrack.getMinBufferSize(rate, CHANNEL_CONFIG, AUDIO_FORMAT)
        if (minBufferSize <= 0) return null
        val minFloor = if (rate >= 44100) 12288 else 8192
        val bufferSize = (minBufferSize * 3).coerceAtLeast(minFloor)
        return try {
            val builder = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(rate)
                        .setChannelMask(CHANNEL_CONFIG)
                        .setEncoding(AUDIO_FORMAT)
                        .build()
                )
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            }
            builder.build().apply {
                setVolume(currentVolume)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error building AudioTrack: ${e.message}", e)
            null
        }
    }

    private fun recreateAudioTrack() {
        synchronized(trackLock) {
            try {
                audioTrack?.pause()
                audioTrack?.flush()
                audioTrack?.release()
            } catch (_: Exception) {}
            audioTrack = createAudioTrackInstance(if (currentSampleRate > 0) currentSampleRate else DEFAULT_SAMPLE_RATE)
            try {
                audioTrack?.play()
            } catch (_: Exception) {}
        }
    }

    fun start(sampleRate: Int = DEFAULT_SAMPLE_RATE) {
        val targetRate = if (sampleRate in 8000..192000) sampleRate else DEFAULT_SAMPLE_RATE
        if (isRunning.get() && currentSampleRate == targetRate) {
            // Asegurar que AudioTrack esté en reproducción activa
            synchronized(trackLock) {
                if (audioTrack?.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    try { audioTrack?.play() } catch (_: Exception) {}
                }
            }
            return
        }
        if (isRunning.get()) stop()

        currentSampleRate = targetRate
        synchronized(trackLock) {
            audioTrack = createAudioTrackInstance(currentSampleRate)
            try {
                audioTrack?.play()
            } catch (e: Exception) {
                Log.e(TAG, "Error starting AudioTrack: ${e.message}")
            }
        }

        isRunning.set(true)
        playbackThread = Thread({
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            } catch (_: Exception) {}

            val buffer = ShortArray(512)
            var rateCheckCounter = 0
            while (isRunning.get()) {
                if (isPaused.get() || isRemotePlaybackMode) {
                    var interrupted = false
                    synchronized(pauseLock) {
                        if (isRunning.get() && (isPaused.get() || isRemotePlaybackMode)) {
                            try {
                                pauseLock.wait(250L)
                            } catch (_: InterruptedException) {
                                interrupted = true
                            }
                        }
                    }
                    if (interrupted) break
                    continue
                }
                if (++rateCheckCounter >= 16) {
                    rateCheckCounter = 0
                    val nativeRate = NativeCoreBridge.getAudioSampleRate()
                    if (nativeRate in 8000..192000 && nativeRate != currentSampleRate) {
                        Log.i(TAG, "Adapting AudioTrack sample rate to core native rate: $currentSampleRate -> $nativeRate Hz")
                        currentSampleRate = nativeRate
                        recreateAudioTrack()
                    }
                }
                val read = NativeCoreBridge.pullAudio(buffer, buffer.size)
                if (read > 0) {
                    synchronized(trackLock) {
                        val track = audioTrack
                        if (track != null) {
                            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                                try { track.play() } catch (_: Exception) {}
                            }
                            val written = track.write(buffer, 0, read)
                            if (written < 0) {
                                Log.w(TAG, "AudioTrack write returned $written, self-healing...")
                                recreateAudioTrack()
                            }
                        }
                    }
                    onAudioChunkPulled?.invoke(buffer, read)
                } else {
                    try {
                        Thread.sleep(2)
                    } catch (e: InterruptedException) {
                        break
                    }
                }
            }
        }, "SFEMU-AudioThread").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    fun stop() {
        isRunning.set(false)
        synchronized(pauseLock) {
            pauseLock.notifyAll()
        }
        val thread = playbackThread
        playbackThread = null
        thread?.interrupt()
        try {
            thread?.join(250)
        } catch (_: Exception) {}

        synchronized(trackLock) {
            try {
                audioTrack?.pause()
                audioTrack?.flush()
                audioTrack?.stop()
                audioTrack?.release()
            } catch (e: Exception) {
                Log.d(TAG, "Error stopping AudioTrack: ${e.message}")
            }
            audioTrack = null
        }
    }
}
