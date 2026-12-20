package com.vista.vods

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

// Vista VODs — плеер записей стримов. Author: Vista

class App : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
    }

    // смайлы чата бывают анимированными (gif / webp)
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .components {
            if (Build.VERSION.SDK_INT >= 28) add(ImageDecoderDecoder.Factory()) else add(GifDecoder.Factory())
        }
        .crossfade(false)
        .build()
}

// ---------------------------------------------------------------- настройки
object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(ctx: Context) {
        sp = ctx.getSharedPreferences("vods", Context.MODE_PRIVATE)
    }

    var server: String
        get() = sp.getString("server", "") ?: ""
        set(v) = sp.edit().putString("server", v).apply()
    var token: String
        get() = sp.getString("token", "") ?: ""
        set(v) = sp.edit().putString("token", v).apply()
    var chatOn: Boolean
        get() = sp.getBoolean("chatOn", true)
        set(v) = sp.edit().putBoolean("chatOn", v).apply()
    var chatFont: Int
        get() = sp.getInt("chatFont", 13)
        set(v) = sp.edit().putInt("chatFont", v).apply()
    var chatBg: Float
        get() = sp.getFloat("chatBg", 0.45f)
        set(v) = sp.edit().putFloat("chatBg", v).apply()
    var chatWidth: Float
        get() = sp.getFloat("chatWidth", 0.32f)
        set(v) = sp.edit().putFloat("chatWidth", v).apply()
    var speed: Float
        get() = sp.getFloat("speed", 1f)
        set(v) = sp.edit().putFloat("speed", v).apply()
    var background: Boolean            // звук продолжает играть при выходе из приложения
        get() = sp.getBoolean("background", true)
        set(v) = sp.edit().putBoolean("background", v).apply()
    var autoPip: Boolean               // кнопка «Домой» во время просмотра — картинка в картинке
        get() = sp.getBoolean("autoPip", true)
        set(v) = sp.edit().putBoolean("autoPip", v).apply()
    var cachedList: String
        get() = sp.getString("cachedList", "") ?: ""
        set(v) = sp.edit().putString("cachedList", v).apply()

    fun chatOffset(id: Long): Int = sp.getInt("choff:$id", 0)
    fun setChatOffset(id: Long, v: Int) {
        if (v == 0) sp.edit().remove("choff:$id").apply() else sp.edit().putInt("choff:$id", v).apply()
    }

    // позиции, которые не удалось отправить (нет сети) — уйдут при следующей загрузке списка
    fun pending(): JSONObject = runCatching { JSONObject(sp.getString("pending", "{}") ?: "{}") }.getOrDefault(JSONObject())
    fun savePending(o: JSONObject) = sp.edit().putString("pending", o.toString()).apply()

    // загрузки: id видео -> id задачи DownloadManager (пока качается)
    fun downloads(): JSONObject = runCatching { JSONObject(sp.getString("dl", "{}") ?: "{}") }.getOrDefault(JSONObject())
    fun saveDownloads(o: JSONObject) = sp.edit().putString("dl", o.toString()).apply()
    // подписи скачанных частей — чтобы список работал без сети
    fun dlMeta(): JSONObject = runCatching { JSONObject(sp.getString("dlMeta", "{}") ?: "{}") }.getOrDefault(JSONObject())
    fun saveDlMeta(o: JSONObject) = sp.edit().putString("dlMeta", o.toString()).apply()

    fun logout() {
        sp.edit().remove("token").remove("cachedList").apply()
    }
}

// ---------------------------------------------------------------- сервер
class Unauthorized : IOException("401")

object Api {
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .build()
    private val JSON = "application/json; charset=utf-8".toMediaType()

    fun normServer(s: String): String =
        s.trim().removePrefix("https://").removePrefix("http://").trimEnd('/').substringBefore('/')

    private fun base(server: String = Prefs.server) = "https://$server"

    private suspend fun call(req: Request): String = withContext(Dispatchers.IO) {
        http.newCall(req).execute().use { r ->
            if (r.code == 401 || r.code == 403) throw Unauthorized()
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.body?.string() ?: ""
        }
    }

    private fun get(path: String, auth: Boolean = true, server: String = Prefs.server): Request =
        Request.Builder().url(base(server) + path).apply { if (auth) header("X-Token", Prefs.token) }.build()

    private fun post(path: String, body: JSONObject, auth: Boolean = true, server: String = Prefs.server): Request =
        Request.Builder().url(base(server) + path).post(body.toString().toRequestBody(JSON))
            .apply { if (auth) header("X-Token", Prefs.token) }.build()

    suspend fun info(server: String) = JSONObject(call(get("/api/app/info", false, server)))
    suspend fun claim(server: String, nonce: String) =
        JSONObject(call(post("/api/app/claim", JSONObject().put("nonce", nonce), false, server)))

    suspend fun check() = JSONObject(call(get("/api/app/check")))
    suspend fun list(): String = call(get("/api/list"))
    suspend fun chat(id: Long): String = call(get("/api/chat/$id"))
    suspend fun pos(id: Long, pos: Double, dur: Double, at: Long) {
        call(post("/api/pos", JSONObject().put("vid", id).put("pos", pos).put("dur", dur).put("at", at)))
    }

    fun streamUrl(id: Long) = base() + "/stream/$id?t=" + URLEncoder.encode(Prefs.token, "UTF-8")
}

// ---------------------------------------------------------------- данные
class Part(
    val id: Long, val n: Int, val dur: Double, val size: Long,
    var pos: Double, var done: Boolean, val chat: Boolean,
)

class Album(
    val key: String, val date: Long, val title: String, val caption: String,
    val author: String, val parts: List<Part>,
) {
    val tags: List<String> = Regex("#[\\p{L}\\p{N}_]+").findAll(caption).map { it.value.lowercase() }.distinct().toList()
    val duration: Double get() = parts.sumOf { it.dur }
    val shownTitle: String get() = title.ifBlank { "Запись от " + fmtDate(date) }
}

class Library(val albums: List<Album>, val cont: List<Long>, val channel: Boolean, val offline: Boolean = false) {
    val byPart: Map<Long, Pair<Album, Part>> = albums.flatMap { a -> a.parts.map { it.id to (a to it) } }.toMap()

    companion object {
        fun parse(s: String, offline: Boolean = false): Library {
            val o = JSONObject(s)
            val albums = mutableListOf<Album>()
            val arr = o.optJSONArray("albums") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val a = arr.getJSONObject(i)
                val ps = a.getJSONArray("parts")
                val parts = (0 until ps.length()).map { j ->
                    val p = ps.getJSONObject(j)
                    Part(p.getLong("id"), p.optInt("n", j + 1), p.optDouble("dur", 0.0), p.optLong("size"),
                        p.optDouble("pos", 0.0), p.optBoolean("done"), p.optBoolean("chat"))
                }
                albums += Album(a.optString("key"), a.optLong("date"), a.optString("title"),
                    a.optString("caption"), a.optString("author"), parts)
            }
            val c = o.optJSONArray("cont") ?: JSONArray()
            val cont = (0 until c.length()).map { c.getJSONObject(it).getLong("id") }
            return Library(albums, cont, o.optBoolean("channel", true), offline)
        }
    }
}

fun fmt(sec: Double): String {
    val s = maxOf(0L, sec.toLong())
    val h = s / 3600; val m = s % 3600 / 60; val x = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, x) else "%d:%02d".format(m, x)
}

fun fmtDate(ts: Long): String =
    java.text.SimpleDateFormat("dd.MM.yy HH:mm", java.util.Locale("ru")).format(java.util.Date(ts * 1000))
