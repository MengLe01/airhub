package me.rerere.tts.controller

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import me.rerere.tts.model.AudioFormat
import me.rerere.tts.model.PlaybackState
import me.rerere.tts.model.PlaybackStatus
import me.rerere.tts.model.TTSResponse
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 播放器：按播放列表的顺序连续播放合成好的音频。
 *
 * 每段音频都是追加到 ExoPlayer 的播放列表末尾（[enqueue]），而不是重新 `setMediaSource`，
 * 这样解码器只建一次，段与段之间既没有重建开销也没有静音空洞；上层通过 [awaitEnd] 等某一段播完。
 */
@OptIn(UnstableApi::class)
class AudioPlayer(context: Context) {
    private val player = ExoPlayer.Builder(context)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                .build(),
            /* handleAudioFocus = */ true,
        )
        .build()
        .apply { setHandleAudioBecomingNoisy(true) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _playbackState = MutableStateFlow(PlaybackState())
    val playbackState: StateFlow<PlaybackState> = _playbackState.asStateFlow()

    private var positionJob: Job? = null

    init {
        // 常驻监听：播放器的状态变化只需要同步到 _playbackState，不需要每段音频挂一次监听
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_BUFFERING -> {
                        _playbackState.update { it.copy(status = PlaybackStatus.Buffering) }
                        stopPositionUpdates()
                    }

                    Player.STATE_READY -> {
                        val isPlaying = player.isPlaying
                        val duration = if (player.duration > 0) player.duration else playbackState.value.durationMs
                        _playbackState.update {
                            it.copy(
                                status = if (isPlaying) PlaybackStatus.Playing else PlaybackStatus.Paused,
                                durationMs = duration,
                                positionMs = player.currentPosition
                            )
                        }
                        if (isPlaying) startPositionUpdates() else stopPositionUpdates()
                    }

                    Player.STATE_ENDED -> {
                        stopPositionUpdates()
                        _playbackState.update {
                            it.copy(
                                status = PlaybackStatus.Ended,
                                positionMs = player.duration.coerceAtLeast(it.positionMs),
                                durationMs = if (player.duration > 0) player.duration else it.durationMs
                            )
                        }
                    }

                    Player.STATE_IDLE -> {
                        stopPositionUpdates()
                        _playbackState.update { it.copy(status = PlaybackStatus.Idle) }
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                stopPositionUpdates()
                _playbackState.update {
                    it.copy(status = PlaybackStatus.Error, errorMessage = error.message)
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                // 播到结尾时 ExoPlayer 同样会回调 isPlaying=false，但那是「播完了」不是「暂停」。
                // 若在这里写成 Paused，上层会停在一个假的暂停态：点播放只走 resume()，
                // 而音频已经播完，表现就是「图标变了但没声音」。
                if (!isPlaying && player.playbackState == Player.STATE_ENDED) {
                    return
                }
                val status = if (isPlaying) PlaybackStatus.Playing else PlaybackStatus.Paused
                _playbackState.update { it.copy(status = status) }
                if (isPlaying) startPositionUpdates() else stopPositionUpdates()
            }
        })
    }

    fun pause() = player.pause()
    fun resume() = player.play()
    fun stop() = player.stop()
    fun clear() = player.clearMediaItems()
    fun release() = player.release()
    fun seekBy(ms: Long) = player.seekTo(player.currentPosition + ms)
    fun setSpeed(speed: Float) {
        player.playbackParameters = PlaybackParameters(speed)
        _playbackState.update { it.copy(speed = speed) }
    }

    /**
     * 把一段音频追加到播放列表末尾。
     *
     * 播放器没在播时才 `prepare()` 并开播；之后每段都只是往现有播放列表里追加，
     * 不重建解码器，也就没有段与段之间的静音。
     *
     * 注意 STATE_ENDED 也要重新起播：上一轮播放自然结束后播放器停在这个状态，
     * 此时只 `addMediaSource` 追加是不会自动播的（表现为点了重放没反应）。
     */
    fun enqueue(response: TTSResponse, mediaId: String) {
        val bytes = if (response.format == AudioFormat.PCM) {
            pcmToWav(response.audioData, response.sampleRate ?: 24000)
        } else response.audioData

        val dataSourceFactory = DataSource.Factory { ByteArrayDataSource(bytes) }
        val mediaSource = ProgressiveMediaSource.Factory(dataSourceFactory)
            .createMediaSource(
                MediaItem.Builder()
                    .setUri(Uri.EMPTY)
                    .setMediaId(mediaId)
                    .build()
            )

        player.addMediaSource(mediaSource)
        when (player.playbackState) {
            Player.STATE_IDLE -> {
                player.prepare()
                player.play()
                markBuffering(response)
            }

            Player.STATE_ENDED -> {
                // 播到结尾后追加新的一段：先跳到最后这一项再播，否则播放器仍停在结尾
                player.seekToDefaultPosition(player.mediaItemCount - 1)
                player.play()
                markBuffering(response)
            }

            else -> Unit
        }
    }

    private fun markBuffering(response: TTSResponse) {
        _playbackState.update {
            it.copy(
                status = PlaybackStatus.Buffering,
                positionMs = 0L,
                durationMs = (response.duration?.times(1000))?.toLong() ?: it.durationMs
            )
        }
    }

    /**
     * 单段播放的兼容入口：清空播放列表后只播这一段，等它播完再返回。
     */
    suspend fun play(response: TTSResponse, mediaId: String) {
        clear()
        enqueue(response, mediaId)
        awaitEnd(mediaId)
    }

    /**
     * 等某一段播完。
     *
     * 判据不是「这一段的 STATE_ENDED」（连播时它后面还有别的媒体项，可能根本不会走到 ENDED），
     * 而是「当前媒体项已经不是这一段了」：切到下一段就说明这段播完了。
     * 播放列表被停掉/清空（STATE_IDLE）同样算结束。
     */
    suspend fun awaitEnd(mediaId: String) = suspendCancellableCoroutine<Unit> { cont ->
        val waiter = EndWaiter(mediaId, cont)
        player.addListener(waiter)
        cont.invokeOnCancellation { waiter.cancel() }
        // 兜底：注册监听之前状态可能已经变了（这一段早就播完切走 / 播放列表被清空），
        // 此后不会再有回调，不补这一下就会一直等下去。
        if (player.currentMediaItem?.mediaId != mediaId) waiter.complete()
    }

    /** 等待一段音频播完的一次性监听。防重复 resume，取消时摘掉监听。 */
    private inner class EndWaiter(
        private val mediaId: String,
        private val continuation: CancellableContinuation<Unit>,
    ) : Player.Listener {
        private var finished = false

        fun complete() {
            if (finished || !continuation.isActive) return
            finished = true
            player.removeListener(this)
            continuation.resume(Unit)
        }

        fun cancel() {
            if (finished) return
            finished = true
            player.removeListener(this)
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // 已经切到下一段（或播放列表空掉了），这一段就算结束
            if (player.currentMediaItem?.mediaId != mediaId) complete()
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED || state == Player.STATE_IDLE) {
                complete()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (finished || !continuation.isActive) return
            finished = true
            player.removeListener(this)
            continuation.resumeWithException(error)
        }
    }

    private fun startPositionUpdates() {
        if (positionJob?.isActive == true) return
        positionJob = scope.launch(Dispatchers.Main.immediate) {
            while (true) {
                _playbackState.update {
                    it.copy(
                        positionMs = player.currentPosition,
                        durationMs = if (player.duration > 0) player.duration else it.durationMs
                    )
                }
                delay(100)
            }
        }
    }

    private fun stopPositionUpdates() {
        positionJob?.cancel()
        positionJob = null
    }

    private fun pcmToWav(
        pcm: ByteArray,
        sampleRate: Int,
        channels: Int = 1,
        bitsPerSample: Int = 16
    ): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val out = ByteArrayOutputStream()
        with(out) {
            write("RIFF".toByteArray())
            write(intToBytes(36 + pcm.size))
            write("WAVE".toByteArray())
            write("fmt ".toByteArray())
            write(intToBytes(16))
            write(shortToBytes(1))
            write(shortToBytes(channels.toShort()))
            write(intToBytes(sampleRate))
            write(intToBytes(byteRate))
            write(shortToBytes((channels * bitsPerSample / 8).toShort()))
            write(shortToBytes(bitsPerSample.toShort()))
            write("data".toByteArray())
            write(intToBytes(pcm.size))
            write(pcm)
        }
        return out.toByteArray()
    }

    private fun intToBytes(value: Int) = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
        ((value shr 16) and 0xFF).toByte(),
        ((value shr 24) and 0xFF).toByte()
    )

    private fun shortToBytes(value: Short) = byteArrayOf(
        (value.toInt() and 0xFF).toByte(),
        ((value.toInt() shr 8) and 0xFF).toByte()
    )
}
