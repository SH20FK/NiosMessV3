package ru.nios.mess.ui.chats

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay
import ru.nios.mess.core.designsystem.statePulse
import java.util.Locale

// MediaPlayer reads from the decrypted buffer without a temporary file or a shareable URI.
private class MemoryMedia(private val bytes: ByteArray) : MediaDataSource() {
    override fun getSize() = bytes.size.toLong()
    override fun close() = Unit
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position < 0 || position >= bytes.size) return -1
        val start = position.toInt()
        val count = minOf(size, bytes.size - start)
        bytes.copyInto(buffer, offset, start, start + count)
        return count
    }
}

private class Playback(private val audio: AudioManager?) : SurfaceHolder.Callback {
    private var player: MediaPlayer? = null
    private var display: SurfaceHolder? = null
    var playing by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var duration by mutableIntStateOf(0)
    var position by mutableIntStateOf(0)
    var aspect by mutableFloatStateOf(1f)
    var focusDenied by mutableStateOf(false)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { if (it < 0) pause() }
        .build()

    private fun operate(action: MediaPlayer.() -> Unit) {
        try {
            player?.action()
        } catch (_: Exception) {
            fail()
        }
    }

    private fun fail() {
        failed = true
        release()
    }

    fun prepare(bytes: ByteArray) {
        try {
            val media = MediaPlayer()
            player = media
            media.setAudioAttributes(attributes)
            media.setDataSource(MemoryMedia(bytes))
            display?.let(media::setDisplay)
            media.setOnVideoSizeChangedListener { _, w, h ->
                if (w > 0 && h > 0) aspect = (w.toFloat() / h).coerceIn(.1f, 10f)
            }
            media.setOnPreparedListener {
                operate {
                    val length = getDuration()
                    if (length <= 0) fail() else this@Playback.duration = length
                }
            }
            media.setOnCompletionListener {
                playing = false
                position = 0
                audio?.abandonAudioFocusRequest(focus)
            }
            media.setOnErrorListener { _, _, _ -> fail(); true }
            media.prepareAsync()
        } catch (_: Exception) {
            fail()
        }
    }

    fun play() = operate {
        focusDenied = audio?.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!focusDenied) {
            start()
            playing = true
        }
    }

    fun pause() {
        if (!playing) return
        playing = false
        operate { this.pause() }
        audio?.abandonAudioFocusRequest(focus)
    }

    fun update() = operate { position = currentPosition.coerceIn(0, this@Playback.duration) }
    fun seek(ms: Int) = operate {
        position = ms.coerceIn(0, this@Playback.duration)
        seekTo(position.toLong(), MediaPlayer.SEEK_CLOSEST)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        display = holder
        operate { setDisplay(holder) }
    }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
    override fun surfaceDestroyed(holder: SurfaceHolder) {
        display = null
        operate { setDisplay(null) }
    }

    fun release() {
        playing = false
        audio?.abandonAudioFocusRequest(focus)
        player?.release()
        player = null
        display = null
    }
}

private fun mediaTime(ms: Int): String =
    String.format(Locale.getDefault(), "%d:%02d", ms / 60000, ms / 1000 % 60)

@Composable
internal fun AttachmentPlayer(bytes: ByteArray, kind: AttachmentKind, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val playback = remember(bytes, context) { Playback(context.getSystemService(AudioManager::class.java)) }
    DisposableEffect(playback) {
        playback.prepare(bytes)
        onDispose { playback.release() }
    }
    LifecycleResumeEffect(playback) { onPauseOrDispose { playback.pause() } }
    LaunchedEffect(playback, playback.playing) {
        while (playback.playing) {
            playback.update()
            delay(200)
        }
    }
    val video = kind == AttachmentKind.Video || kind == AttachmentKind.Circle
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        if (playback.failed) {
            Text("Не удалось воспроизвести файл")
            return@Column
        }
        if (video) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                key(playback) {
                    AndroidView(factory = {
                        SurfaceView(it).apply {
                            setSecure(true)
                            holder.addCallback(playback)
                        }
                    }, modifier = Modifier.aspectRatio(playback.aspect))
                }
            }
        }
        if (playback.duration == 0) {
            Text("Подготовка к воспроизведению…", style = MaterialTheme.typography.bodyMedium)
            return@Column
        }
        var seek by remember(playback) { mutableStateOf<Float?>(null) }
        val position = seek?.toInt() ?: playback.position
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilledIconButton(
                onClick = { if (playback.playing) playback.pause() else playback.play() },
                modifier = Modifier.size(48.dp).statePulse(playback.playing),
            ) {
                if (playback.playing) Icon(Icons.Rounded.Pause, "Пауза")
                else Icon(Icons.Rounded.PlayArrow, "Воспроизвести")
            }
            Slider(position.toFloat(), onValueChange = { seek = it },
                modifier = Modifier.weight(1f).semantics { contentDescription = "Перемотка" },
                onValueChangeFinished = {
                    seek?.let { playback.seek(it.toInt()) }
                    seek = null
                }, valueRange = 0f..playback.duration.toFloat())
        }
        Text("${mediaTime(position)} / ${mediaTime(playback.duration)}",
            style = MaterialTheme.typography.labelLarge)
        if (playback.focusDenied) Text("Звук сейчас занят. Повторите позже")
    }
}
