package com.vista.vods

import android.app.DownloadManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

// ---------------------------------------------------------------- позиция просмотра
object Sync {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Запомнить позицию: на сервер, а без сети — в очередь. */
    fun save(part: Part, pos: Double, dur: Double) {
        part.pos = pos
        part.done = dur > 0 && pos >= dur - 60
        val at = System.currentTimeMillis() / 1000
        scope.launch {
            try {
                Api.pos(part.id, pos, dur, at)
            } catch (e: Exception) {
                synchronized(this@Sync) {
                    val p = Prefs.pending()
                    p.put(part.id.toString(), JSONObject().put("pos", pos).put("dur", dur).put("at", at))
                    Prefs.savePending(p)
                }
            }
        }
    }

    /** Отправить накопленное без сети. Возвращает позиции, которые новее серверных. */
    suspend fun flush(): Map<Long, Double> {
        val p = synchronized(this) { Prefs.pending() }
        val local = mutableMapOf<Long, Double>()
        val left = JSONObject()
        for (k in p.keys()) {
            val o = p.getJSONObject(k)
            local[k.toLong()] = o.getDouble("pos")
            try {
                Api.pos(k.toLong(), o.getDouble("pos"), o.optDouble("dur", 0.0), o.getLong("at"))
            } catch (e: Unauthorized) {
                throw e
            } catch (e: Exception) {
                left.put(k, o)
            }
        }
        synchronized(this) {
            val now = Prefs.pending()
            for (k in p.keys()) if (!left.has(k)) now.remove(k)
            Prefs.savePending(now)
        }
        return local
    }
}

// ---------------------------------------------------------------- загрузки на телефон
object Dl {
    fun file(ctx: Context, id: Long) = File(ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "$id.mp4")
    fun chatFile(ctx: Context, id: Long) = File(File(ctx.filesDir, "chat").apply { mkdirs() }, "$id.json")

    private fun dm(ctx: Context) = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    fun isActive(id: Long) = Prefs.downloads().has(id.toString())
    fun isDone(ctx: Context, id: Long) = !isActive(id) && file(ctx, id).exists()

    fun start(ctx: Context, album: Album, part: Part) {
        if (isActive(part.id) || isDone(ctx, part.id)) return
        file(ctx, part.id).delete()
        val name = album.shownTitle + if (album.parts.size > 1) " · ч.${part.n}" else ""
        val req = DownloadManager.Request(Uri.parse(Api.streamUrl(part.id)))
            .setTitle(name)
            .setDescription("Vista VODs")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(true)
            .setDestinationInExternalFilesDir(ctx, Environment.DIRECTORY_MOVIES, "${part.id}.mp4")
        val dmId = dm(ctx).enqueue(req)
        Prefs.saveDownloads(Prefs.downloads().put(part.id.toString(), dmId))
        // подпись — чтобы скачанное было видно в списке без сети
        val meta = Prefs.dlMeta()
        meta.put(part.id.toString(), JSONObject()
            .put("key", album.key).put("date", album.date).put("title", album.title)
            .put("caption", album.caption).put("author", album.author)
            .put("n", part.n).put("dur", part.dur).put("size", part.size).put("chat", part.chat))
        Prefs.saveDlMeta(meta)
        if (part.chat) CoroutineScope(Dispatchers.IO).launch {
            runCatching { chatFile(ctx, part.id).writeText(Api.chat(part.id)) }
        }
    }

    fun delete(ctx: Context, id: Long) {
        val d = Prefs.downloads()
        if (d.has(id.toString())) {
            runCatching { dm(ctx).remove(d.getLong(id.toString())) }
            d.remove(id.toString()); Prefs.saveDownloads(d)
        }
        file(ctx, id).delete()
        chatFile(ctx, id).delete()
        val meta = Prefs.dlMeta(); meta.remove(id.toString()); Prefs.saveDlMeta(meta)
    }

    /** Прогресс активных загрузок (0..1); завершённые убирает из списка активных. */
    fun progress(ctx: Context): Map<Long, Float> {
        val d = Prefs.downloads()
        if (d.length() == 0) return emptyMap()
        val out = mutableMapOf<Long, Float>()
        val byDm = d.keys().asSequence().associate { d.getLong(it) to it.toLong() }
        val q = DownloadManager.Query().setFilterById(*byDm.keys.toLongArray())
        val seen = mutableSetOf<Long>()
        dm(ctx).query(q)?.use { c ->
            val iId = c.getColumnIndex(DownloadManager.COLUMN_ID)
            val iSt = c.getColumnIndex(DownloadManager.COLUMN_STATUS)
            val iDone = c.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            val iTot = c.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
            while (c.moveToNext()) {
                val vid = byDm[c.getLong(iId)] ?: continue
                seen += vid
                when (c.getInt(iSt)) {
                    DownloadManager.STATUS_SUCCESSFUL -> d.remove(vid.toString())
                    DownloadManager.STATUS_FAILED -> { d.remove(vid.toString()); file(ctx, vid).delete() }
                    else -> {
                        val tot = c.getLong(iTot)
                        out[vid] = if (tot > 0) c.getLong(iDone).toFloat() / tot else 0f
                    }
                }
            }
        }
        for (vid in byDm.values) if (vid !in seen) d.remove(vid.toString())   // задачу удалили из системы
        Prefs.saveDownloads(d)
        return out
    }

    /** Скачанные части как библиотека — когда нет сети. */
    fun offlineLibrary(ctx: Context): Library {
        val meta = Prefs.dlMeta()
        val groups = linkedMapOf<String, MutableList<Pair<JSONObject, Long>>>()
        for (k in meta.keys()) {
            val id = k.toLong()
            if (!isDone(ctx, id)) continue
            val o = meta.getJSONObject(k)
            groups.getOrPut(o.optString("key", k)) { mutableListOf() } += o to id
        }
        val albums = groups.values.map { list ->
            val o = list.first().first
            val parts = list.sortedBy { it.first.optInt("n") }.map { (p, id) ->
                Part(id, p.optInt("n", 1), p.optDouble("dur"), p.optLong("size"), 0.0, false, p.optBoolean("chat"))
            }
            Album(o.optString("key"), o.optLong("date"), o.optString("title"), o.optString("caption"),
                o.optString("author"), parts)
        }.sortedByDescending { it.date }
        return Library(albums, emptyList(), true, offline = true)
    }
}

// ---------------------------------------------------------------- плеер (один на всё приложение)
object PlayerHolder {
    private var p: ExoPlayer? = null

    fun get(ctx: Context): ExoPlayer = p ?: run {
        val app = ctx.applicationContext
        val http = OkHttpDataSource.Factory(Api.http)
        val ds = DefaultDataSource.Factory(app, http)          // и сеть, и файлы на телефоне
        ExoPlayer.Builder(app)
            .setMediaSourceFactory(DefaultMediaSourceFactory(ds))
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)                  // наушники выдернули — пауза
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build().also { p = it }
    }

    fun mediaItem(ctx: Context, album: Album, part: Part): MediaItem {
        val local = Dl.file(ctx, part.id)
        val uri = if (Dl.isDone(ctx, part.id)) Uri.fromFile(local) else Uri.parse(Api.streamUrl(part.id))
        return MediaItem.Builder()
            .setUri(uri)
            .setMediaId(part.id.toString())
            .setMediaMetadata(MediaMetadata.Builder()
                .setTitle(album.shownTitle)
                .setArtist(album.author.ifBlank { null })
                .setSubtitle(if (album.parts.size > 1) "Часть ${part.n} из ${album.parts.size}" else null)
                .build())
            .build()
    }

    fun release() {
        p?.release(); p = null
    }
}

/** Фоновое воспроизведение и уведомление с кнопками (Media3 делает его сам). */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this, PlayerHolder.get(this)).setSessionActivity(open).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val pl = session?.player
        if (pl == null || !pl.playWhenReady || pl.mediaItemCount == 0 || pl.playbackState == Player.STATE_ENDED) {
            pl?.pause()
            stopSelf()
        }
    }

    override fun onDestroy() {
        session?.release(); session = null
        PlayerHolder.release()
        super.onDestroy()
    }
}
