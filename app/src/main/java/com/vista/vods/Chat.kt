package com.vista.vods

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max

// ---------------------------------------------------------------- данные чата (формат рекордера)
class ChatMsg(
    val idx: Int, val t: Double, val nick: String, val color: Color, val badges: List<String>,
    val frags: List<Any>,      // String или Pair(ключ смайла, текст)
    val kind: String, val sys: String,
)

class ChatData(val emotes: Map<String, String>, val badges: Map<String, String>, val msgs: List<ChatMsg>) {
    /** Индекс первого сообщения позже момента t. */
    fun upper(t: Double): Int {
        var lo = 0; var hi = msgs.size
        while (lo < hi) { val m = (lo + hi) ushr 1; if (msgs[m].t <= t) lo = m + 1 else hi = m }
        return lo
    }

    companion object {
        private fun map(o: JSONObject?): Map<String, String> =
            o?.keys()?.asSequence()?.associateWith { o.getString(it) } ?: emptyMap()

        fun parse(s: String): ChatData {
            val o = JSONObject(s)
            val arr = o.optJSONArray("msgs") ?: JSONArray()
            val msgs = ArrayList<ChatMsg>(arr.length())
            for (i in 0 until arr.length()) {
                val m = arr.getJSONObject(i)
                val fr = m.optJSONArray("f") ?: JSONArray()
                val frags = (0 until fr.length()).map { j ->
                    when (val x = fr.get(j)) {
                        is JSONArray -> Pair(x.optString(0), x.optString(1, x.optString(0)))
                        else -> x.toString()
                    }
                }
                val b = m.optJSONArray("b") ?: JSONArray()
                val nick = m.optString("n")
                msgs += ChatMsg(i, m.optDouble("t"), nick, nickColor(m.optString("c"), nick),
                    (0 until b.length()).map { b.getString(it) }, frags, m.optString("k"), m.optString("s"))
            }
            return ChatData(map(o.optJSONObject("emotes")), map(o.optJSONObject("badges")), msgs)
        }
    }
}

private val TW = listOf(0xFF0000, 0x0000FF, 0x008000, 0xB22222, 0xFF7F50, 0x9ACD32, 0xFF4500, 0x2E8B57,
    0xDAA520, 0xD2691E, 0x5F9EA0, 0x1E90FF, 0xFF69B4, 0x8A2BE2, 0x00FF7F)

/** Цвет ника; тёмные цвета осветляются, чтобы читались на тёмном фоне. */
fun nickColor(c: String, name: String): Color {
    var rgb = c.removePrefix("#").toIntOrNull(16)
    if (rgb == null || c.length !in 6..7) {
        var h = 0
        for (ch in name) h = h * 31 + ch.code
        rgb = TW[Math.floorMod(h, TW.size)]
    }
    val r = (rgb shr 16 and 255) / 255f; val g = (rgb shr 8 and 255) / 255f; val b = (rgb and 255) / 255f
    val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
    if (lum >= 0.42f) return Color(r, g, b)
    val hsl = FloatArray(3)
    androidx.core.graphics.ColorUtils.RGBToHSL((r * 255).toInt(), (g * 255).toInt(), (b * 255).toInt(), hsl)
    hsl[1] = minOf(hsl[1], 0.9f); hsl[2] = if (lum < 0.15f) 0.72f else 0.64f
    return Color(androidx.core.graphics.ColorUtils.HSLToColor(hsl))
}

private val BADGE_FB = mapOf(
    "broadcaster" to ("🎥" to 0xFFE91916), "moderator" to ("⚔" to 0xFF00AD03), "vip" to ("◆" to 0xFFE005B9),
    "subscriber" to ("★" to 0xFF8205B4), "founder" to ("★" to 0xFF8205B4), "partner" to ("✓" to 0xFF9147FF),
    "premium" to ("♛" to 0xFF00A0D6), "turbo" to ("⚡" to 0xFF59399A),
)

// ---------------------------------------------------------------- панель чата
/**
 * Лента чата, синхронная с видео. [positionSec] — текущая секунда видео.
 * Новые сообщения появляются снизу, старые плавно уезжают вверх.
 */
@Composable
fun ChatPanel(
    data: ChatData, positionSec: () -> Double, offsetSec: Int, fontSp: Int, bgAlpha: Float,
    modifier: Modifier = Modifier, solid: Boolean = false,
) {
    val shown = remember(data) { mutableStateListOf<ChatMsg>() }
    val state = rememberLazyListState()
    LaunchedEffect(data, offsetSec) {
        var lastIdx = -1
        var lastT = -1e9
        while (true) {
            val t = positionSec() + offsetSec
            val idx = data.upper(t)
            if (lastIdx < 0 || t < lastT - 1 || t - lastT > 20 || idx - lastIdx > 150) {
                shown.clear()                                    // перемотка — перестраиваем
                for (i in max(0, idx - 50) until idx) shown.add(0, data.msgs[i])
            } else if (idx > lastIdx) {
                for (i in lastIdx until idx) shown.add(0, data.msgs[i])
            }
            while (shown.size > 100) shown.removeAt(shown.size - 1)
            if (idx != lastIdx && state.firstVisibleItemIndex <= 1) state.scrollToItem(0)
            lastIdx = idx; lastT = t
            delay(250)
        }
    }
    val bg = if (solid) Color(0xFF0D0D0F) else Color.Black.copy(alpha = bgAlpha)
    Box(modifier
        .background(bg, if (solid) RoundedCornerShape(0.dp) else RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp))
        // мягкое исчезновение сверху
        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .drawWithContent {
            drawContent()
            drawRect(Brush.verticalGradient(0f to Color.Transparent, 0.18f to Color.Black), blendMode = BlendMode.DstIn)
        }
    ) {
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 4.dp), state = state,
            reverseLayout = true, userScrollEnabled = false) {
            items(shown, key = { it.idx }) { m ->
                ChatLine(data, m, fontSp, solid, Modifier.animateItem())
            }
        }
    }
}

@Composable
private fun ChatLine(data: ChatData, m: ChatMsg, fontSp: Int, solid: Boolean, modifier: Modifier) {
    val inline = HashMap<String, InlineTextContent>()
    val text = buildAnnotatedString {
        if (m.sys.isNotBlank()) {
            withStyle(SpanStyle(color = Color(0xFFE5D7FF))) { append(m.sys) }
            if (m.frags.isEmpty()) return@buildAnnotatedString
            append("\n")
        }
        for (b in m.badges) {
            val url = data.badges[b]
            val set = b.substringBefore('/')
            val fb = BADGE_FB[set]
            if (url != null) {
                val key = "b:$b"
                appendInlineContent(key, "▪")
                inline[key] = InlineTextContent(Placeholder(1.15.em, 1.15.em, PlaceholderVerticalAlign.Center)) {
                    AsyncImage(model = url, contentDescription = set, modifier = Modifier.fillMaxSize())
                }
                append(" ")
            } else if (fb != null) {
                withStyle(SpanStyle(background = Color(fb.second), color = Color.White, fontSize = 0.8.em)) {
                    append(" ${fb.first} ")
                }
                append(" ")
            }
        }
        withStyle(SpanStyle(color = m.color, fontWeight = FontWeight.Bold)) { append(m.nick) }
        val action = m.kind == "a"
        append(if (action) " " else ": ")
        for (f in m.frags) {
            if (f is Pair<*, *>) {
                val k = f.first as String
                val alt = f.second as String
                val url = data.emotes[k]
                if (url == null) { append(alt); continue }
                val key = "e:$k"
                appendInlineContent(key, alt)
                if (key !in inline) inline[key] = InlineTextContent(
                    Placeholder(2.em, 1.7.em, PlaceholderVerticalAlign.Center)) {
                    AsyncImage(model = url, contentDescription = alt, modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit)
                }
            } else if (action) {
                withStyle(SpanStyle(color = m.color)) { append(f.toString()) }
            } else append(f.toString())
        }
    }
    val style = TextStyle(
        color = Color.White, fontSize = fontSp.sp, lineHeight = (fontSp * 1.4f).sp,
        shadow = if (solid) null else Shadow(Color.Black, blurRadius = 3f),
    )
    val mod = if (m.kind == "s")
        modifier.fillMaxWidth().padding(vertical = 3.dp)
            .background(Color(0x52914BFF), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 3.dp)
    else modifier.fillMaxWidth().padding(vertical = 1.5.dp)
    Text(text, mod, style = style, inlineContent = inline)
}
