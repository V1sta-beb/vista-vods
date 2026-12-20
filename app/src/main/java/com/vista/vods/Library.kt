package com.vista.vods

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Загрузить список с сервера (или из кэша / скачанного, если сети нет). */
suspend fun loadLibrary(act: MainActivity): String? {
    return try {
        val local = runCatching { Sync.flush() }.getOrElse { if (it is Unauthorized) throw it; emptyMap() }
        val s = Api.list()
        Prefs.cachedList = s
        val lib = Library.parse(s)
        for ((id, pos) in local) lib.byPart[id]?.second?.let { it.pos = pos }
        act.library = lib
        null
    } catch (e: Unauthorized) {
        act.logout()
        "Доступ закрыт — войдите заново."
    } catch (e: Exception) {
        val cached = Prefs.cachedList
        act.library = if (cached.isNotBlank()) Library.parse(cached, offline = true) else Dl.offlineLibrary(act)
        "Нет связи с сервером — показываю сохранённое."
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LibraryScreen(act: MainActivity) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var q by remember { mutableStateOf("") }
    var author by remember { mutableStateOf("") }
    var tag by remember { mutableStateOf("") }
    var onlyDl by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    val progress = remember { mutableStateMapOf<Long, Float>() }
    var dlTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        if (act.library == null || act.library?.offline == true) { refreshing = true; error = loadLibrary(act); refreshing = false }
        // ключ продлевается сам, если до конца меньше месяца
        runCatching { Api.check().optString("token").takeIf { it.isNotBlank() }?.let { Prefs.token = it } }
    }
    // вернулись из плеера / в приложение — обновить «Продолжить» и полоски просмотра
    LaunchedEffect(act.libReload) {
        if (act.libReload == 0) return@LaunchedEffect
        delay(700)                                 // даём уйти последней позиции
        error = loadLibrary(act)
    }
    // прогресс загрузок
    LaunchedEffect(Unit) {
        while (true) {
            val p = Dl.progress(ctx)
            progress.clear(); progress.putAll(p)
            dlTick++
            delay(if (p.isEmpty()) 5000 else 1000)
        }
    }

    val lib = act.library
    val tick = dlTick                 // меняется при каждой проверке загрузок — карточки перерисуются
    PullToRefreshBox(isRefreshing = refreshing, onRefresh = {
        scope.launch { refreshing = true; error = loadLibrary(act); refreshing = false }
    }, modifier = Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Записи", fontSize = 24.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    if (lib?.offline == true) Icon(Ic.Offline, "Без сети", tint = Hint, modifier = Modifier.padding(end = 4.dp))
                    IconButton(onClick = { settings = true }) { Icon(Ic.Gear, "Настройки") }
                }
                if (error != null) Text(error!!, color = Hint, fontSize = 13.sp, modifier = Modifier.padding(bottom = 6.dp))
                OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text("Поиск: название, #тег, дата") },
                    leadingIcon = { Icon(Ic.Search, null) },
                    trailingIcon = { if (q.isNotEmpty()) IconButton({ q = "" }) { Icon(Ic.Close, "Очистить") } },
                    shape = RoundedCornerShape(12.dp))
            }
            if (lib == null) {
                item { Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
                return@LazyColumn
            }
            // фильтры
            val authors = lib.albums.groupingBy { it.author }.eachCount().filterKeys { it.isNotBlank() }
                .entries.sortedByDescending { it.value }
            item {
                LazyRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        FilterChip(onlyDl, { onlyDl = !onlyDl }, label = { Text("⬇ Скачанные") })
                    }
                    items(authors) { (a, n) ->
                        FilterChip(author == a, { author = if (author == a) "" else a }, label = { Text("$a  $n") })
                    }
                }
            }
            val tags = lib.albums.filter { author.isBlank() || it.author == author }
                .flatMap { it.tags }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(20)
            if (tags.isNotEmpty()) item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(tags) { (t, n) ->
                        FilterChip(tag == t, { tag = if (tag == t) "" else t }, label = { Text("$t  $n") })
                    }
                }
            }
            val words = q.trim().lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
            val shown = lib.albums.filter { a ->
                (author.isBlank() || a.author == author) &&
                    (tag.isBlank() || tag in a.tags) &&
                    (!onlyDl || a.parts.any { Dl.isDone(ctx, it.id) || Dl.isActive(it.id) }) &&
                    (words.isEmpty() || run {
                        val hay = (a.caption + " " + a.author + " " + fmtDate(a.date)).lowercase()
                        words.all { hay.contains(it.removePrefix("@")) }
                    })
            }
            val filtering = words.isNotEmpty() || author.isNotBlank() || tag.isNotBlank() || onlyDl
            // «Продолжить просмотр»
            val cont = lib.cont.mapNotNull { lib.byPart[it] }
            if (!filtering && cont.isNotEmpty()) {
                item { SectionTitle("Продолжить просмотр") }
                item {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(cont, key = { it.second.id }) { (a, p) -> ContinueCard(a, p) { act.open(a, p) } }
                    }
                }
            }
            item {
                SectionTitle(if (filtering) "Найдено: ${shown.size} · ${fmt(shown.sumOf { it.duration })}"
                else "Все записи: ${shown.size}")
            }
            if (shown.isEmpty()) item { Text("Ничего не найдено", color = Hint, modifier = Modifier.padding(24.dp)) }
            items(shown, key = { it.key + it.parts.first().id }) { a ->
                AlbumCard(act, a, lib.offline, progress, tick, onTag = { tag = if (tag == it) "" else it })
            }
        }
    }

    if (settings) SettingsDialog(act) { settings = false }
}

@Composable
private fun SectionTitle(t: String) {
    Text(t.uppercase(), color = Hint, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.sp, modifier = Modifier.padding(start = 4.dp, top = 18.dp, bottom = 8.dp))
}

@Composable
private fun ContinueCard(a: Album, p: Part, onClick: () -> Unit) {
    Column(Modifier.width(230.dp).clip(RoundedCornerShape(12.dp)).background(Bg2).clickable(onClick = onClick)) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 10.dp)) {
            Text(a.shownTitle, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text((if (a.parts.size > 1) "Часть ${p.n}/${a.parts.size} · " else "") + "${fmt(p.pos)} из ${fmt(p.dur)}",
                color = Hint, fontSize = 13.sp)
        }
        Bar(if (p.dur > 0) (p.pos / p.dur).toFloat() else 0f, 3)
    }
}

@Composable
private fun Bar(frac: Float, h: Int) {
    Box(Modifier.fillMaxWidth().height(h.dp)) {
        Box(Modifier.fillMaxWidth(frac.coerceIn(0f, 1f)).fillMaxHeight().background(RedBar))
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun AlbumCard(act: MainActivity, a: Album, offline: Boolean, progress: Map<Long, Float>,
                      @Suppress("UNUSED_PARAMETER") tick: Int, onTag: (String) -> Unit) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(12.dp)).background(Bg2)
        .padding(horizontal = 12.dp, vertical = 11.dp)) {
        if (a.author.isNotBlank()) Text(a.author, color = Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Text(a.shownTitle, fontWeight = FontWeight.SemiBold)
        Text("${fmtDate(a.date)} · " + (if (a.parts.size > 1) "${a.parts.size} ч. · " else "") + fmt(a.duration),
            color = Hint, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp, bottom = 6.dp))
        if (a.tags.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(bottom = 8.dp)) {
            for (t in a.tags) Text(t, color = Accent, fontSize = 12.sp, modifier = Modifier.clickable { onTag(t) })
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (p in a.parts) {
                val done = Dl.isDone(ctx, p.id)
                val prog = progress[p.id]
                val playable = !offline || done
                var menu by remember { mutableStateOf(false) }
                Box {
                    Row(Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0x297F7F7F))
                        .combinedClickable(
                            onClick = {
                                if (playable) act.open(a, p)
                                else Toast.makeText(ctx, "Без сети можно смотреть только скачанное", Toast.LENGTH_SHORT).show()
                            },
                            onLongClick = { menu = true }),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column {
                            Text((if (a.parts.size > 1) "Ч.${p.n} · " else "▶ ") + fmt(p.dur) + if (p.done) " ✓" else "",
                                color = if (p.done || !playable) Hint else Color.White, fontSize = 13.sp,
                                modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 5.dp))
                            if (p.pos > 5 && !p.done && p.dur > 0) Box(Modifier.width(80.dp)) { Bar((p.pos / p.dur).toFloat(), 2) }
                        }
                        // значок загрузки: нет / качается / скачано
                        Box(Modifier.size(30.dp).clickable {
                            when {
                                done || prog != null -> menu = true
                                offline -> {}
                                else -> { Dl.start(ctx, a, p); Toast.makeText(ctx, "Скачиваю…", Toast.LENGTH_SHORT).show() }
                            }
                        }, contentAlignment = Alignment.Center) {
                            when {
                                done -> Icon(Ic.Done, "Скачано", tint = Accent, modifier = Modifier.size(18.dp))
                                prog != null -> CircularProgressIndicator(progress = { prog }, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                !offline -> Icon(Ic.Download, "Скачать", tint = Hint, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                    DropdownMenu(menu, { menu = false }) {
                        if (done || prog != null) DropdownMenuItem(
                            text = { Text(if (done) "Удалить с телефона" else "Отменить загрузку") },
                            leadingIcon = { Icon(Ic.Delete, null) },
                            onClick = { menu = false; Dl.delete(ctx, p.id) })
                        else if (!offline) DropdownMenuItem(
                            text = { Text("Скачать на телефон") }, leadingIcon = { Icon(Ic.Download, null) },
                            onClick = { menu = false; Dl.start(ctx, a, p) })
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsDialog(act: MainActivity, onClose: () -> Unit) {
    var bg by remember { mutableStateOf(Prefs.background) }
    var pip by remember { mutableStateOf(Prefs.autoPip) }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClose) { Text("Готово") } },
        dismissButton = { TextButton({ onClose(); act.logout() }) { Text("Выйти", color = RedBar) } },
        title = { Text("Настройки") },
        text = {
            Column {
                Text("Сервер: ${Prefs.server}", color = Hint, fontSize = 13.sp)
                Spacer(Modifier.height(12.dp))
                SwitchRow("Звук в фоне", "Видео продолжает играть, когда приложение свёрнуто или экран выключен", bg) {
                    bg = it; Prefs.background = it
                }
                SwitchRow("Картинка в картинке", "Кнопка «Домой» во время просмотра сворачивает видео в окошко", pip) {
                    pip = it; Prefs.autoPip = it
                }
            }
        },
    )
}

@Composable
fun SwitchRow(title: String, sub: String, on: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title)
            Text(sub, color = Hint, fontSize = 12.sp, lineHeight = 15.sp)
        }
        Switch(on, set)
    }
}
