package com.vista.vods

import android.content.pm.ActivityInfo
import android.view.ViewGroup
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

@OptIn(UnstableApi::class)
@Composable
private fun VideoSurface(modifier: Modifier, playing: Boolean) {
    val ctx = LocalContext.current
    AndroidView(
        modifier = modifier,
        factory = {
            PlayerView(it).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                setShutterBackgroundColor(android.graphics.Color.BLACK)
                setBackgroundColor(android.graphics.Color.BLACK)
                player = PlayerHolder.get(ctx)
            }
        },
        update = { it.keepScreenOn = playing },
        onRelease = { it.player = null },
    )
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(act: MainActivity, album: Album, part: Part, landscape: Boolean) {
    val ctx = LocalContext.current
    val player = remember { PlayerHolder.get(ctx) }
    var isPlaying by remember { mutableStateOf(player.isPlaying) }
    var state by remember { mutableIntStateOf(player.playbackState) }
    var posMs by remember { mutableLongStateOf(0L) }
    var durMs by remember { mutableLongStateOf(0L) }
    var bufMs by remember { mutableLongStateOf(0L) }
    var error by remember { mutableStateOf<String?>(null) }
    var ui by remember { mutableStateOf(true) }
    var sheet by remember { mutableStateOf(false) }
    var fx by remember { mutableStateOf<String?>(null) }
    var seeking by remember { mutableStateOf<Float?>(null) }
    var chat by remember(part.id) { mutableStateOf<ChatData?>(null) }
    var chatOn by remember { mutableStateOf(Prefs.chatOn) }
    var chatOff by remember(part.id) { mutableIntStateOf(Prefs.chatOffset(part.id)) }
    var chatFont by remember { mutableIntStateOf(Prefs.chatFont) }
    var chatBg by remember { mutableFloatStateOf(Prefs.chatBg) }
    var chatW by remember { mutableFloatStateOf(Prefs.chatWidth) }
    var speed by remember { mutableFloatStateOf(Prefs.speed) }
    val idx = album.parts.indexOf(part)
    val prev = album.parts.getOrNull(idx - 1)
    val next = album.parts.getOrNull(idx + 1)

    // ---------- загрузка видео
    LaunchedEffect(part.id) {
        error = null
        if (player.currentMediaItem?.mediaId != part.id.toString()) {
            player.setMediaItem(PlayerHolder.mediaItem(ctx, album, part))
            player.prepare()
            if (part.pos > 5 && (part.dur <= 0 || part.pos < part.dur - 30)) {
                player.seekTo((part.pos * 1000).toLong())
                Toast.makeText(ctx, "Продолжено с ${fmt(part.pos)}", Toast.LENGTH_SHORT).show()
            }
        }
        player.setPlaybackSpeed(speed)
        player.play()
        act.updatePip()
    }
    // ---------- чат: с телефона (если скачан) или с сервера
    LaunchedEffect(part.id) {
        if (!part.chat) return@LaunchedEffect
        chat = withContext(Dispatchers.IO) {
            runCatching {
                val f = Dl.chatFile(ctx, part.id)
                val s = if (f.exists()) f.readText() else Api.chat(part.id).also { if (Dl.isDone(ctx, part.id)) f.writeText(it) }
                ChatData.parse(s)
            }.getOrNull()
        }
    }
    // ---------- события плеера
    DisposableEffect(part.id) {
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(p: Boolean) {
                isPlaying = p
                act.updatePip()
                if (!p && player.duration > 0) Sync.save(part, player.currentPosition / 1000.0, player.duration / 1000.0)
            }
            override fun onPlaybackStateChanged(s: Int) {
                state = s
                if (s == Player.STATE_ENDED) {
                    Sync.save(part, player.duration / 1000.0, player.duration / 1000.0)
                    if (next != null) act.open(album, next)
                }
            }
            override fun onPlayerError(e: PlaybackException) {
                error = when (e.errorCode) {
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "Нет связи с сервером"
                    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "Сервер не отдал видео"
                    else -> "Не удалось воспроизвести (${e.errorCodeName})"
                }
            }
        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }
    // ---------- позиция: на экран — 4 раза в секунду, на сервер — раз в 5 с
    LaunchedEffect(part.id) {
        var n = 0
        while (true) {
            posMs = player.currentPosition
            durMs = player.duration.coerceAtLeast(0)
            bufMs = player.bufferedPosition
            if (++n % 20 == 0 && player.isPlaying && durMs > 0) Sync.save(part, posMs / 1000.0, durMs / 1000.0)
            delay(250)
        }
    }
    // ---------- панель прячется сама
    LaunchedEffect(ui, isPlaying, sheet, seeking) {
        if (ui && isPlaying && !sheet && seeking == null) { delay(3000); ui = false }
    }
    LaunchedEffect(fx) { if (fx != null) { delay(650); fx = null } }

    fun seekBy(sec: Int) {
        player.seekTo((player.currentPosition + sec * 1000L).coerceIn(0, maxOf(0, player.duration - 500)))
        posMs = player.currentPosition
    }
    fun toggle() { if (player.isPlaying) player.pause() else { if (state == Player.STATE_ENDED) player.seekTo(0); player.play() } }

    val full = act.fullscreen || landscape || act.inPip
    val chatShown = chatOn && chat != null

    // ---------- видео с панелью управления
    @Composable
    fun VideoBox(modifier: Modifier) {
        Box(modifier.background(Color.Black).pointerInput(part.id) {
            detectTapGestures(
                onTap = { ui = !ui },
                onDoubleTap = { o ->
                    val w = size.width
                    when {
                        o.x < w * 0.36f -> { seekBy(-10); fx = "−10 с" }
                        o.x > w * 0.64f -> { seekBy(10); fx = "+10 с" }
                        else -> toggle()
                    }
                },
            )
        }) {
            VideoSurface(Modifier.fillMaxSize(), isPlaying)
            if (state == Player.STATE_BUFFERING) CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
            fx?.let {
                Text(it, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp,
                    modifier = Modifier.align(if (it.startsWith("−")) Alignment.CenterStart else Alignment.CenterEnd)
                        .padding(horizontal = 48.dp))
            }
            // чат поверх видео (горизонтально / во весь экран / в окошке PiP)
            val c = chat
            if (full && chatShown && c != null) {
                ChatPanel(c, { player.currentPosition / 1000.0 }, chatOff,
                    if (act.inPip) 9 else chatFont, chatBg,
                    Modifier.align(Alignment.CenterEnd)
                        .fillMaxWidth(if (act.inPip) 0.42f else chatW)
                        .fillMaxHeight(if (act.inPip) 1f else 0.3333f))
            }
            if (error != null && !act.inPip) {
                Column(Modifier.align(Alignment.Center).background(Color(0xCC000000), RoundedCornerShape(12.dp)).padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(error!!, color = Color.White)
                    TextButton({ error = null; player.prepare(); player.play() }) { Text("Повторить") }
                }
            }
            if (!act.inPip) AnimatedVisibility(ui || seeking != null || !isPlaying, Modifier.fillMaxSize(), enter = fadeIn(), exit = fadeOut()) {
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                    0f to Color(0x99000000), 0.25f to Color.Transparent, 0.6f to Color.Transparent, 1f to Color(0xC0000000)))) {
                    // верх: назад и название (во весь экран)
                    if (full) Row(Modifier.align(Alignment.TopStart).fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconBtn(Ic.Back, "Назад") { if (act.fullscreen) act.setFullscreen(false) else act.closePlayer() }
                        Column(Modifier.weight(1f)) {
                            Text(album.shownTitle, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (album.parts.size > 1) Text("Часть ${part.n} из ${album.parts.size}", color = Color(0xCCFFFFFF), fontSize = 12.sp)
                        }
                    }
                    // центр
                    Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        if (album.parts.size > 1) IconBtn(Ic.Prev, "Предыдущая часть", enabled = prev != null) { prev?.let { act.open(album, it) } }
                        IconBtn(Ic.Replay10, "Назад 10 с") { seekBy(-10) }
                        IconButton({ toggle() }, Modifier.size(64.dp).background(Color(0x66000000), RoundedCornerShape(32.dp))) {
                            Icon(if (isPlaying) Ic.Pause else Ic.Play, "Пуск/пауза", tint = Color.White, modifier = Modifier.size(40.dp))
                        }
                        IconBtn(Ic.Forward10, "Вперёд 10 с") { seekBy(10) }
                        if (album.parts.size > 1) IconBtn(Ic.Next, "Следующая часть", enabled = next != null) { next?.let { act.open(album, it) } }
                    }
                    // низ: перемотка и кнопки
                    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .then(if (full) Modifier.navigationBarsPadding() else Modifier).padding(horizontal = 6.dp)) {
                        val dur = durMs.coerceAtLeast(1)
                        Slider(
                            value = seeking ?: (posMs.toFloat() / dur).coerceIn(0f, 1f),
                            onValueChange = { seeking = it },
                            onValueChangeFinished = { seeking?.let { player.seekTo((it * dur).toLong()); posMs = (it * dur).toLong() }; seeking = null },
                            colors = SliderDefaults.colors(thumbColor = RedBar, activeTrackColor = RedBar,
                                inactiveTrackColor = Color(0x55FFFFFF)),
                            modifier = Modifier.fillMaxWidth().height(28.dp),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val shownPos = seeking?.let { (it * dur).toLong() } ?: posMs
                            Text("${fmt(shownPos / 1000.0)} / ${fmt(durMs / 1000.0)}", color = Color.White, fontSize = 13.sp,
                                modifier = Modifier.padding(start = 8.dp))
                            Spacer(Modifier.weight(1f))
                            if (speed != 1f) Text("${trimSpeed(speed)}×", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.background(Color(0x33FFFFFF), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp))
                            if (chat != null) IconBtn(Ic.Chat, "Чат", tint = if (chatOn) Accent else Color.White) {
                                chatOn = !chatOn; Prefs.chatOn = chatOn
                            }
                            IconBtn(Ic.Pip, "Картинка в картинке") { act.enterPip() }
                            IconBtn(Ic.Gear, "Настройки") { sheet = true }
                            IconBtn(if (full) Ic.FsExit else Ic.Fs, "Весь экран") {
                                if (full) {
                                    act.setFullscreen(false)
                                    if (landscape) act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                                } else act.setFullscreen(true)
                            }
                        }
                    }
                }
            }
        }
    }

    if (full) {
        VideoBox(Modifier.fillMaxSize())
    } else {
        Column(Modifier.fillMaxSize()) {
            VideoBox(Modifier.fillMaxWidth().aspectRatio(16f / 9f))
            // название и части
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconBtn(Ic.Back, "К списку", tint = Accent) { act.closePlayer() }
                Column(Modifier.weight(1f)) {
                    Text(album.shownTitle, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(fmtDate(album.date) + if (album.parts.size > 1) " · часть ${part.n} из ${album.parts.size}" else "",
                        color = Hint, fontSize = 13.sp)
                }
            }
            if (album.parts.size > 1) LazyRow(Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(album.parts) { _, p ->
                    FilterChip(p.id == part.id, { act.open(album, p) },
                        label = { Text("Ч.${p.n} · ${fmt(p.dur)}" + if (p.done) " ✓" else "") })
                }
            }
            val c = chat
            if (chatShown && c != null) {
                ChatPanel(c, { player.currentPosition / 1000.0 }, chatOff, chatFont, chatBg,
                    Modifier.fillMaxWidth().weight(1f).padding(top = 4.dp), solid = true)
            } else if (part.chat && chat == null) {
                Text("Загружаю чат…", color = Hint, fontSize = 13.sp, modifier = Modifier.padding(16.dp))
            }
        }
    }

    // ---------- настройки
    if (sheet) {
        ModalBottomSheet(onDismissRequest = { sheet = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 24.dp)) {
                SheetTitle("Скорость")
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (s in SPEEDS) FilterChip(speed == s, {
                        speed = s; Prefs.speed = s; player.setPlaybackSpeed(s)
                    }, label = { Text("${trimSpeed(s)}×", fontSize = 12.sp) }, modifier = Modifier.weight(1f))
                }
                if (chat != null) {
                    SheetTitle("Чат")
                    SwitchRow("Показывать чат", "Справа поверх видео, а вертикально — под видео", chatOn) {
                        chatOn = it; Prefs.chatOn = it
                    }
                    Stepper("Шрифт", "$chatFont sp", {
                        chatFont = (chatFont - 1).coerceAtLeast(9); Prefs.chatFont = chatFont
                    }, { chatFont = (chatFont + 1).coerceAtMost(24); Prefs.chatFont = chatFont }, "A−", "A+")
                    Stepper("Сдвиг", if (chatOff == 0) "0 с" else "на ${kotlin.math.abs(chatOff)} с ${if (chatOff > 0) "раньше" else "позже"}",
                        { chatOff += 2; Prefs.setChatOffset(part.id, chatOff) },
                        { chatOff -= 2; Prefs.setChatOffset(part.id, chatOff) }, "раньше", "позже")
                    Text("Фон", modifier = Modifier.padding(top = 8.dp))
                    Slider(chatBg, { chatBg = it; Prefs.chatBg = it }, valueRange = 0f..0.9f)
                    Text("Ширина панели поверх видео")
                    Slider(chatW, { chatW = it; Prefs.chatWidth = it }, valueRange = 0.15f..0.6f)
                }
                SheetTitle("Приложение")
                var bg by remember { mutableStateOf(Prefs.background) }
                SwitchRow("Звук в фоне", "Продолжать, когда приложение свёрнуто или экран выключен", bg) { bg = it; Prefs.background = it }
                var pip by remember { mutableStateOf(Prefs.autoPip) }
                SwitchRow("Картинка в картинке при выходе", "Кнопка «Домой» сворачивает видео в окошко", pip) {
                    pip = it; Prefs.autoPip = it; act.updatePip()
                }
                val local = Dl.isDone(ctx, part.id)
                Text(if (local) "Эта часть скачана — играет с телефона" else "Эта часть играет с сервера",
                    color = Hint, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
            }
        }
    }
}

private fun trimSpeed(s: Float) = if (s % 1f == 0f) s.toInt().toString() else s.toString()

@Composable
private fun SheetTitle(t: String) {
    Text(t.uppercase(), color = Hint, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp,
        modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
}

@Composable
private fun Stepper(title: String, value: String, minus: () -> Unit, plus: () -> Unit, minusLabel: String, plusLabel: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f))
        OutlinedButton(minus, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp)) { Text(minusLabel) }
        Text(value, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(110.dp).padding(horizontal = 6.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        OutlinedButton(plus, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp)) { Text(plusLabel) }
    }
}

@Composable
private fun IconBtn(icon: ImageVector, desc: String, enabled: Boolean = true, tint: Color = Color.White, onClick: () -> Unit) {
    IconButton(onClick, enabled = enabled) {
        Icon(icon, desc, tint = if (enabled) tint else tint.copy(alpha = 0.3f))
    }
}
