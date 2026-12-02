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

    // 只在播放时轮询位置，暂停就停，避免空转
    LaunchedEffect(isPlaying) {
        while (isPlaying) {
            positionMs = player.currentPosition
            delay(200)
        }
    }

    return remember(player) {
        CacheAudioPlayer(
            player = player,
            stateProvider = { CacheAudioState(loadedKey, isPlaying, positionMs, durationMs) },
            onLoadedKeyChange = { loadedKey = it },
        )
    }
}

/** 播放器的对外状态。 */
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
) {
    val state: CacheAudioState get() = stateProvider()

    /** 当前载入的条目键；暂停时也有值。 */
    val currentKey: String? get() = stateProvider().key

    /** 某条是否正在播。 */
    fun isPlaying(key: String): Boolean = stateProvider().let { it.key == key && it.isPlaying }

    /** 点同一条：在播就暂停，暂停就继续；点别的：换过去从头播。 */
    fun toggle(key: String, file: File) {
        val current = stateProvider()
        if (current.key == key) {
            if (current.isPlaying) player.pause() else player.play()
            return
        }
        player.stop()
        player.clearMediaItems()
        player.setMediaItem(MediaItem.fromUri(file.toUri()))
        player.prepare()
        player.play()
        onLoadedKeyChange(key)
    }

    /** 停止并卸载当前条目。 */
    fun stop() {
        player.stop()
        player.clearMediaItems()
        onLoadedKeyChange(null)
    }
}
