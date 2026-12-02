package me.rerere.rikkahub.ui.pages.setting.files

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.delay
import java.io.File

/**
 * 管理页试听用的独立播放器。
 *
 * 不复用朗读用的 [me.rerere.tts.controller.AudioPlayer]：那个是单例，内部有连播队列与
 * 等待播放结束的状态机，被两端共用会互相打断、状态也会串。
 * 这里只需要「播一个文件、播完就停」，所以单开一个 ExoPlayer。
 *
 * 列表卡片和详情弹窗共用同一个实例，所以在详情里点播放时卡片上的图标会同步变化，
 * 也不会出现两路声音同时响。
 */
@Composable
fun rememberCacheAudioPlayer(context: Context): CacheAudioPlayer {
    val player = remember {
        ExoPlayer.Builder(context.applicationContext).build().apply {
            repeatMode = Player.REPEAT_MODE_OFF
        }
    }
    // 当前载入的条目（暂停时仍保留，用来让按钮显示「继续」而不是「播放」）
    var loadedKey by remember { mutableStateOf<String?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED || state == Player.STATE_IDLE) {
                    isPlaying = false
                    if (state == Player.STATE_IDLE) loadedKey = null
                }
                val duration = player.duration
                if (duration > 0) durationMs = duration
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    // 只在播放时轮询位置，暂停就停，避免空转。
    //
    // ExoPlayer 没有「播放进度」的回调（官方明确要求调用方自己按间隔查询 currentPosition），
    // 所以这里只能轮询。间隔取 100ms：界面上的进度条另外用动画补间（ProgressIndicatorDefaults
    // .ProgressAnimationSpec），取样比动画更密，动画就不会跑完一段再停下来等下一个值，看起来是连续的。
    LaunchedEffect(isPlaying) {
        while (isPlaying) {
            positionMs = player.currentPosition
            delay(100)
        }
    }

    return remember(player) {
        CacheAudioPlayer(
            player = player,
            stateProvider = { CacheAudioState(loadedKey, isPlaying, positionMs, durationMs) },
            onLoadedKeyChange = { loadedKey = it },
            // 位置和时长只在播放时更新，播完会停在末尾。换条目或重新开始时主动归零，
            // 免得进度条在第一次轮询之前还停在上一条的满格上。
            onResetPlayback = {
                positionMs = 0L
                durationMs = 0L
            },
        )
    }
}

data class CacheAudioState(
    val key: String?,
    val isPlaying: Boolean,
    val positionMs: Long,
    val durationMs: Long,
)

/** 一条文件播完即停的极简播放器。 */
class CacheAudioPlayer(
    private val player: ExoPlayer,
    private val stateProvider: () -> CacheAudioState,
    private val onLoadedKeyChange: (String?) -> Unit,
    private val onResetPlayback: () -> Unit,
) {
    val state: CacheAudioState get() = stateProvider()

    /** 当前载入的条目键；暂停时也有值。 */
    val currentKey: String? get() = stateProvider().key

    fun isPlaying(key: String): Boolean = stateProvider().let { it.key == key && it.isPlaying }

    fun toggle(key: String, file: File) {
        val current = stateProvider()
        if (current.key == key) {
            when {
                current.isPlaying -> player.pause()
                // 播完之后不能再直接 play()：ExoPlayer 停在 STATE_ENDED，playWhenReady 本来就是
                // true，再调一次不会有任何变化，按钮看起来就像点了没反应。必须先 seekTo(0)
                // 让播放器离开结束状态，它才会重新从头播（此时 playWhenReady 仍是 true，
                // 紧接着的 play() 是兜底，防止中途被别处 pause 过）。
                else -> {
                    if (player.playbackState == Player.STATE_ENDED) {
                        player.seekTo(0)
                        onResetPlayback()
                    }
                    player.play()
                }
            }
            return
        }
        player.stop()
        player.clearMediaItems()
        player.setMediaItem(MediaItem.fromUri(file.toUri()))
        player.prepare()
        onResetPlayback()
        player.play()
        onLoadedKeyChange(key)
    }

    fun stop() {
        player.stop()
        player.clearMediaItems()
        onLoadedKeyChange(null)
        onResetPlayback()
    }
}
