package com.vista.vods

import android.Manifest
import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.util.Rational
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.security.SecureRandom

class MainActivity : ComponentActivity() {
    // что сейчас играет (null — список)
    var playing by mutableStateOf<Pair<Album, Part>?>(null)
    var library by mutableStateOf<Library?>(null)
    var loggedIn by mutableStateOf(false)
    var inPip by mutableStateOf(false)
    var fullscreen by mutableStateOf(false)
    var libReload by mutableIntStateOf(0)        // +1 — список перечитать с сервера
    private var controller: ListenableFuture<MediaController>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loggedIn = Prefs.token.isNotBlank() && Prefs.server.isNotBlank()
        // подключение к фоновой службе: она показывает уведомление и держит звук в фоне
        controller = MediaController.Builder(this,
            SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
        setContent {
            VodsTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Root(this)
                }
            }
        }
    }

    override fun onDestroy() {
        controller?.let { MediaController.releaseFuture(it) }
        super.onDestroy()
    }

    // ---------- картинка в картинке
    private fun pipParams(): PictureInPictureParams {
        val p = PlayerHolder.get(this)
        val vs = p.videoSize
        val r = if (vs.width > 0 && vs.height > 0) Rational(vs.width, vs.height) else Rational(16, 9)
        val clamped = when {
            r.toFloat() > 2.39f -> Rational(239, 100)
            r.toFloat() < 1 / 2.39f -> Rational(100, 239)
            else -> r
        }
        val b = PictureInPictureParams.Builder().setAspectRatio(clamped)
        if (Build.VERSION.SDK_INT >= 31) {
            b.setAutoEnterEnabled(playing != null && Prefs.autoPip && p.isPlaying)
            b.setSeamlessResizeEnabled(true)
        }
        return b.build()
    }

    fun enterPip() {
        if (playing == null) return
        runCatching { enterPictureInPictureMode(pipParams()) }
            .onFailure { Toast.makeText(this, "Картинка в картинке недоступна", Toast.LENGTH_SHORT).show() }
    }

    fun updatePip() {
        if (Build.VERSION.SDK_INT >= 26) runCatching { setPictureInPictureParams(pipParams()) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // на Android 12+ это делает setAutoEnterEnabled
        if (Build.VERSION.SDK_INT < 31 && playing != null && Prefs.autoPip && PlayerHolder.get(this).isPlaying) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        // окошко закрыли крестиком: activity остаётся остановленной — ставим паузу
        if (!isInPictureInPictureMode && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            PlayerHolder.get(this).pause()
        }
    }

    override fun onRestart() {
        super.onRestart()
        if (playing == null) libReload++          // вернулись в приложение — свежий список
    }

    override fun onStop() {
        super.onStop()
        val p = PlayerHolder.get(this)
        playing?.let { (_, part) -> if (p.duration > 0) Sync.save(part, p.currentPosition / 1000.0, p.duration / 1000.0) }
        // без «звука в фоне» — пауза (в окошке PiP продолжаем)
        if (!Prefs.background && !inPip) p.pause()
    }

    // ---------- полный экран: горизонтально, без системных панелей
    fun goFullscreen(on: Boolean) {
        fullscreen = on
        requestedOrientation = if (on) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        immersive(on)
    }

    fun immersive(on: Boolean) {
        val c = WindowCompat.getInsetsController(window, window.decorView)
        if (on) {
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        } else c.show(WindowInsetsCompat.Type.systemBars())
    }

    fun open(album: Album, part: Part) {
        playing = album to part
    }

    fun closePlayer() {
        val p = PlayerHolder.get(this)
        playing?.let { (_, part) -> if (p.duration > 0) Sync.save(part, p.currentPosition / 1000.0, p.duration / 1000.0) }
        p.pause()
        p.clearMediaItems()
        playing = null
        libReload++
        if (fullscreen) goFullscreen(false)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        updatePip()
    }

    fun logout() {
        closePlayer()
        Prefs.logout()
        library = null
        loggedIn = false
    }
}

@Composable
fun Root(act: MainActivity) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    // в горизонтальном положении на экране плеера — системные панели прячем
    LaunchedEffect(landscape, act.playing != null, act.fullscreen) {
        act.immersive(act.fullscreen || (landscape && act.playing != null))
    }
    // уведомления (Android 13+) — нужны для кнопок плеера в шторке и прогресса загрузок
    val notif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(act.loggedIn) {
        if (act.loggedIn && Build.VERSION.SDK_INT >= 33) notif.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    if (!act.loggedIn) {
        LoginScreen(act)
        return
    }
    val pl = act.playing
    if (pl != null) {
        BackHandler { if (act.fullscreen) act.goFullscreen(false) else act.closePlayer() }
        PlayerScreen(act, pl.first, pl.second, landscape)
    } else {
        LibraryScreen(act)
    }
}

// ---------------------------------------------------------------- вход через бота
@Composable
fun LoginScreen(act: MainActivity) {
    var server by remember { mutableStateOf(Prefs.server) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var nonce by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    // ждём подтверждения в боте
    LaunchedEffect(nonce) {
        val n = nonce ?: return@LaunchedEffect
        val srv = Prefs.server
        val until = System.currentTimeMillis() + 10 * 60_000
        while (System.currentTimeMillis() < until) {
            delay(2000)
            val r = runCatching { Api.claim(srv, n) }.getOrNull() ?: continue
            if (r.optBoolean("ok")) {
                Prefs.token = r.getString("token")
                act.loggedIn = true
                return@LaunchedEffect
            }
        }
        busy = false; nonce = null
        status = "Время ожидания вышло. Нажмите «Войти» ещё раз."
    }

    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Vista VODs", fontSize = 28.sp, style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(6.dp))
        Text("Записи стримов из вашего канала", color = Hint, textAlign = TextAlign.Center)
        Spacer(Modifier.height(28.dp))
        OutlinedTextField(
            value = server, onValueChange = { server = it }, singleLine = true,
            label = { Text("Адрес плеера") }, placeholder = { Text("имя.duckdns.org") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(), enabled = !busy,
        )
        Spacer(Modifier.height(16.dp))
        Button(
            enabled = !busy && server.isNotBlank(),
            modifier = Modifier.fillMaxWidth().height(50.dp),
            onClick = {
                busy = true; status = "Подключаюсь…"
                val srv = Api.normServer(server)
                scope.launch {
                    try {
                        val info = Api.info(srv)
                        val bot = info.optString("bot")
                        if (bot.isBlank()) throw IllegalStateException("сервер не назвал бота")
                        Prefs.server = srv
                        val bytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
                        val n = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
                        nonce = n
                        status = "Подтвердите вход в Telegram (бот @$bot), потом вернитесь сюда."
                        act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/$bot?start=app_$n")))
                    } catch (e: Exception) {
                        busy = false
                        val m = e.message ?: e.javaClass.simpleName
                        status = "Не получилось подключиться к $srv: $m." +
                            if (m.contains("404")) "\nНужен сервер плеера версии 2.1 или новее." else ""
                    }
                }
            },
        ) {
            if (busy && nonce == null) CircularProgressIndicator(Modifier.height(22.dp), strokeWidth = 2.dp)
            else Text("Войти через Telegram")
        }
        Spacer(Modifier.height(16.dp))
        if (status.isNotBlank()) Text(status, color = Hint, textAlign = TextAlign.Center)
        if (nonce != null) {
            Spacer(Modifier.height(12.dp))
            CircularProgressIndicator()
        }
    }
}
