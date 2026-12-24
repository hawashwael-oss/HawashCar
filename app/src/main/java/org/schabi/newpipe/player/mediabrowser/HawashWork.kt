package org.schabi.newpipe.player.mediabrowser

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.preference.PreferenceManager
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.rxjava3.RxWorker
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.schedulers.Schedulers
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit
import okhttp3.Request
import org.schabi.newpipe.DownloaderImpl
import org.schabi.newpipe.NewPipeDatabase
import org.schabi.newpipe.R
import org.schabi.newpipe.database.feed.model.FeedGroupEntity
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.local.feed.FeedDatabaseManager
import org.schabi.newpipe.local.feed.service.FeedLoadManager
import org.schabi.newpipe.local.playlist.LocalPlaylistManager
import org.schabi.newpipe.streams.io.StoredDirectoryHelper
import org.schabi.newpipe.streams.io.StoredFileHelper
import org.schabi.newpipe.util.ExtractorHelper
import us.shandian.giga.get.DownloadMission
import us.shandian.giga.get.FinishedMission
import us.shandian.giga.get.sqlite.FinishedMissionStore

/**
 * Hawash Car: Hintergrund-Jobs – nur WorkManager mit Bedingungen, keine Dauerdienste.
 */
object HawashWork {
    private const val TAG = "HawashWork"
    private const val FEED_WORK = "hawash_car_feed"
    private const val FAV_WORK = "hawash_car_favorites"
    private const val FAV_CONTINUE = "hawash_car_favorites_more"
    private const val FAV_NOW = "hawash_car_favorites_now"
    internal const val KEY_MANUAL = "manual"
    private const val BIDI_MARKS = "\u200E\u200F\u061C\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069\uFEFF"

    @Volatile
    private var lastFeedTrigger = 0L

    private fun prefs(c: Context) = PreferenceManager.getDefaultSharedPreferences(c)

    @JvmStatic
    fun feedEnabled(c: Context) = prefs(c).getBoolean(c.getString(R.string.hawash_feed_auto_key), true)

    @JvmStatic
    fun favoritesEnabled(c: Context) = prefs(c).getBoolean(c.getString(R.string.hawash_fav_download_key), true)

    @JvmStatic
    fun favoritesLimitBytes(c: Context): Long {
        val gb = prefs(c).getString(c.getString(R.string.hawash_fav_limit_key), "5")?.toLongOrNull() ?: 5L
        return gb * 1024L * 1024L * 1024L
    }

    private var prefListener: android.content.SharedPreferences.OnSharedPreferenceChangeListener? = null

    /** Beim App-Start: Jobs einplanen und bei Änderungen in den Einstellungen neu planen. */
    @JvmStatic
    fun init(context: Context) {
        val app = context.applicationContext
        schedule(app)
        val keys = setOf(
            app.getString(R.string.hawash_feed_auto_key),
            app.getString(R.string.hawash_fav_download_key)
        )
        prefListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in keys) schedule(app)
        }.also { prefs(app).registerOnSharedPreferenceChangeListener(it) }
    }

    /** Jobs einplanen bzw. abmelden, je nach Einstellung. */
    @JvmStatic
    fun schedule(context: Context) {
        try {
            val wm = WorkManager.getInstance(context)
            if (feedEnabled(context)) {
                val request = PeriodicWorkRequestBuilder<HawashFeedWorker>(3, TimeUnit.HOURS)
                    .setConstraints(
                        Constraints.Builder()
                            .setRequiredNetworkType(NetworkType.UNMETERED)
                            .setRequiresBatteryNotLow(true)
                            .build()
                    ).build()
                wm.enqueueUniquePeriodicWork(FEED_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
            } else {
                wm.cancelUniqueWork(FEED_WORK)
            }
            if (favoritesEnabled(context)) {
                val request = PeriodicWorkRequestBuilder<HawashFavoritesWorker>(12, TimeUnit.HOURS)
                    .setConstraints(favoritesConstraints(manual = false))
                    .build()
                // UPDATE: geänderte Bedingungen gelten auch für schon geplante Jobs
                wm.enqueueUniquePeriodicWork(FAV_WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
            } else {
                wm.cancelUniqueWork(FAV_WORK)
                wm.cancelUniqueWork(FAV_CONTINUE)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Jobs konnten nicht eingeplant werden", e)
        }
    }

    /**
     * Automatisch: WLAN + Ladekabel (kein Leerlauf mehr nötig – der kam fast nie zustande).
     * Manuell ("Jetzt herunterladen"): nur WLAN.
     */
    private fun favoritesConstraints(manual: Boolean) = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.UNMETERED)
        .setRequiresStorageNotLow(true)
        .apply { if (!manual) setRequiresCharging(true) }
        .build()

    /** Knopf "★-Favoriten jetzt herunterladen": startet sofort, sobald WLAN da ist. */
    @JvmStatic
    fun downloadFavoritesNow(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            FAV_NOW,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<HawashFavoritesWorker>()
                .setConstraints(favoritesConstraints(manual = true))
                .setInputData(androidx.work.workDataOf(KEY_MANUAL to true))
                .build()
        )
    }

    /** Ist für Audio-Downloads ein Ordner eingestellt? Ohne ihn kann nichts geladen werden. */
    @JvmStatic
    fun hasAudioFolder(context: Context): Boolean = !prefs(context)
        .getString(context.getString(R.string.download_path_audio_key), null).isNullOrEmpty()

    /** Beginnt der Name mit ★ (auch ☆, ⭐ oder * zählen)? */
    @JvmStatic
    fun isFavoriteName(name: String?): Boolean {
        // Unsichtbare Richtungszeichen (kommen bei arabischen Namen oft automatisch davor) ignorieren
        val n = (name ?: "").trimStart { it.isWhitespace() || it in BIDI_MARKS }
        return n.startsWith("★") || n.startsWith("☆") || n.startsWith("⭐") || n.startsWith("*")
    }

    /** Anzahl der Favoriten-Playlists (für die Rückmeldung beim Knopf). */
    @JvmStatic
    fun favoritePlaylistCount(context: Context): Int = try {
        LocalPlaylistManager(NewPipeDatabase.getInstance(context)).getPlaylists().blockingFirst()
            .count { isFavoriteName(it.orderingName) }
    } catch (_: Throwable) {
        -1
    }

    internal fun continueFavorites(context: Context, manual: Boolean) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            FAV_CONTINUE,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<HawashFavoritesWorker>()
                .setConstraints(favoritesConstraints(manual))
                .setInputData(androidx.work.workDataOf(KEY_MANUAL to manual))
                .setInitialDelay(15, TimeUnit.MINUTES)
                .build()
        )
    }

    /**
     * Abos-Ordner in Android Auto geöffnet: wenn der Stand älter als 1 Stunde ist und Netz da
     * ist, einmal aktualisieren und danach [onDone] aufrufen.
     */
    @JvmStatic
    fun refreshFeedIfStale(context: Context, onDone: Runnable) {
        if (!feedEnabled(context) || !HawashLocal.isOnline(context)) return
        val now = System.currentTimeMillis()
        if (now - lastFeedTrigger < 10 * 60 * 1000L) return
        lastFeedTrigger = now
        Single.fromCallable {
            FeedDatabaseManager(context).oldestSubscriptionUpdate(FeedGroupEntity.GROUP_ALL_ID)
                .blockingFirst().firstOrNull()
                ?.isAfter(OffsetDateTime.now().minusHours(1)) != true
        }
            .flatMap { stale ->
                if (stale) {
                    FeedLoadManager(context).startLoading(FeedGroupEntity.GROUP_ALL_ID, false).map { true }
                } else {
                    Single.just(false)
                }
            }
            .subscribeOn(Schedulers.io())
            .subscribe(
                { refreshed -> if (refreshed) onDone.run() },
                { e -> Log.w(TAG, "Abos konnten nicht aktualisiert werden: $e") }
            )
    }
}

/** Aktualisiert den Abo-Feed (alle 3 Stunden, nur WLAN, nicht bei niedrigem Akku). */
class HawashFeedWorker(context: Context, params: WorkerParameters) : RxWorker(context, params) {
    override fun createWork(): Single<Result> {
        if (!HawashWork.feedEnabled(applicationContext)) return Single.just(Result.success())
        return FeedLoadManager(applicationContext)
            .startLoading(FeedGroupEntity.GROUP_ALL_ID, false)
            .map { Result.success() }
            .onErrorReturnItem(Result.success())
    }
}

/**
 * Lädt (WLAN + Ladekabel, oder per Knopf nur WLAN) alle Titel aus ★-Playlists als Audio herunter.
 * Pro Lauf höchstens ~8 Minuten Arbeit; gibt es mehr zu tun, wird ein weiterer Lauf geplant.
 */
class HawashFavoritesWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    private val ctx = applicationContext
    private val deadline = System.currentTimeMillis() + 8 * 60 * 1000L

    data class Wanted(val serviceId: Int, val url: String, val title: String)

    override fun doWork(): Result {
        // manuell gestartet → auch wenn der nächtliche Download ausgeschaltet ist
        val manual = inputData.getBoolean(HawashWork.KEY_MANUAL, false)
        if (!manual && !HawashWork.favoritesEnabled(ctx)) return Result.success()
        // Nachtlauf, Fortsetzung und Knopf dürfen nicht gleichzeitig laden – sonst werden Titel
        // doppelt geladen und die Liste der Auto-Downloads überschreibt sich gegenseitig.
        if (!running.tryLock()) {
            Log.i(TAG, "Favoriten-Download läuft schon – dieser Lauf entfällt")
            return Result.success()
        }
        try {
            return runLocked(manual)
        } finally {
            running.unlock()
        }
    }

    private fun runLocked(manual: Boolean): Result {
        try {
            val dir = downloadDir() ?: return Result.success()
            val wanted = favorites()
            val wantedKeys = wanted.map { HawashOffline.key(it.url) }.toSet()
            val autos = HawashOffline.autoDownloads(ctx)
            // Einträge entfernen, deren Datei inzwischen weg ist
            autos.removeAll { !HawashOffline.exists(ctx, it.uri) }
            HawashOffline.saveAutoDownloads(ctx, autos)

            val limit = HawashWork.favoritesLimitBytes(ctx)
            for (w in wanted) {
                if (isStopped) return Result.success()
                if (System.currentTimeMillis() > deadline) {
                    HawashWork.continueFavorites(ctx, manual)
                    return Result.success()
                }
                if (HawashOffline.uriFor(ctx, w.url) != null) continue // schon offline
                try {
                    downloadOne(dir, w, autos, wantedKeys, limit)
                } catch (e: OutOfSpaceException) {
                    Log.i(TAG, "Speicherlimit erreicht – keine weiteren Downloads")
                    break
                } catch (e: Throwable) {
                    Log.w(TAG, "Download fehlgeschlagen: ${w.title}: $e")
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Favoriten-Job fehlgeschlagen", e)
        }
        return Result.success()
    }

    private class OutOfSpaceException : Exception()

    private fun downloadDir(): StoredDirectoryHelper? {
        val path = PreferenceManager.getDefaultSharedPreferences(ctx)
            .getString(ctx.getString(R.string.download_path_audio_key), null)
        if (path.isNullOrEmpty()) {
            Log.i(TAG, "Kein Download-Ordner für Audio eingestellt")
            return null
        }
        return try {
            StoredDirectoryHelper(ctx, Uri.parse(path), "audio")
        } catch (e: Throwable) {
            Log.w(TAG, "Download-Ordner nicht nutzbar", e)
            null
        }
    }

    private fun favorites(): List<Wanted> {
        val manager = LocalPlaylistManager(NewPipeDatabase.getInstance(ctx))
        val result = LinkedHashMap<String, Wanted>()
        manager.getPlaylists().blockingFirst()
            .filter { HawashWork.isFavoriteName(it.orderingName) }
            .forEach { playlist ->
                manager.getPlaylistStreams(playlist.uid).blockingFirst().forEach { entry ->
                    val s = entry.streamEntity
                    result.putIfAbsent(HawashOffline.key(s.url), Wanted(s.serviceId, s.url, s.title))
                }
            }
        return result.values.toList()
    }

    /** Audio in guter Qualität: m4a (~128 kbit/s), sonst Opus. */
    private fun pickAudio(streams: List<AudioStream>): AudioStream? {
        val progressive = streams.filter {
            it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.isUrl
        }
        val m4a = progressive.filter { it.format == MediaFormat.M4A }.maxByOrNull { it.averageBitrate }
        return m4a ?: progressive.filter { it.format == MediaFormat.WEBMA_OPUS }.maxByOrNull { it.averageBitrate }
    }

    private fun downloadOne(
        dir: StoredDirectoryHelper,
        w: Wanted,
        autos: MutableList<HawashOffline.AutoDownload>,
        wantedKeys: Set<String>,
        limit: Long
    ) {
        val info = ExtractorHelper.getStreamInfo(w.serviceId, w.url, false).blockingGet()
        val audio = pickAudio(info.audioStreams) ?: return
        val estimate = maxOf(
            (audio.averageBitrate.coerceAtLeast(128).toLong() * 1000L / 8L) * maxOf(info.duration, 60L),
            1024L * 1024L
        )

        // Platz schaffen: nur automatisch geladene, die in keiner ★-Playlist mehr sind, ältere zuerst
        var used = autos.sumOf { it.size }
        while (used + estimate > limit) {
            val victim = autos.filter { it.key !in wantedKeys }.minByOrNull { it.time }
                ?: throw OutOfSpaceException()
            deleteAuto(victim)
            autos.remove(victim)
            HawashOffline.saveAutoDownloads(ctx, autos)
            used = autos.sumOf { it.size }
        }
        if (dir.freeStorageSpace in 0 until estimate + 300L * 1024L * 1024L) throw OutOfSpaceException()

        val ext = if (audio.format == MediaFormat.M4A) "m4a" else "webm"
        val mime = if (audio.format == MediaFormat.M4A) "audio/mp4" else "audio/webm"
        val safeName = w.title.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), "_").take(120).ifBlank { "Hawash Car" }
        val file = dir.createUniqueFile("$safeName.$ext", mime) ?: return
        val size = try {
            fetch(audio.content, file)
        } catch (e: Throwable) {
            runCatching { file.delete() }
            throw e
        }

        // in NewPipe als fertigen Download eintragen (erscheint auch in "Downloads")
        val now = System.currentTimeMillis()
        val mission = DownloadMission(arrayOf(audio.content), file, 'a', null).apply {
            source = w.url
            length = size
            timestamp = now
        }
        FinishedMissionStore(ctx).addFinishedMission(mission)
        autos.add(HawashOffline.AutoDownload(HawashOffline.key(w.url), file.uri.toString(), w.url, size, now))
        HawashOffline.saveAutoDownloads(ctx, autos)
        HawashOffline.invalidate()
    }

    /** Lädt in 1-MB-Stücken (Range-Anfragen) – so wie NewPipes eigener Downloader. */
    private fun fetch(url: String, file: StoredFileHelper): Long {
        val client = DownloaderImpl.getInstance().client
        val chunk = 1024L * 1024L
        var pos = 0L
        var total = -1L
        file.stream.use { out ->
            val buffer = ByteArray(64 * 1024)
            while (total < 0 || pos < total) {
                if (isStopped) throw IllegalStateException("abgebrochen")
                val end = if (total > 0) minOf(pos + chunk, total) - 1 else pos + chunk - 1
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", DownloaderImpl.USER_AGENT)
                    .header("Range", "bytes=$pos-$end")
                    .build()
                client.newCall(request).execute().use { response ->
                    if (response.code != 206 && response.code != 200) {
                        throw IllegalStateException("HTTP ${response.code}")
                    }
                    if (total < 0) {
                        total = response.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                            ?: response.body.contentLength().takeIf { response.code == 200 } ?: -1L
                    }
                    val body = response.body
                    var read = 0L
                    body.byteStream().use { input ->
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            read += n
                        }
                    }
                    pos += read
                    if (read == 0L) throw IllegalStateException("keine Daten")
                    if (response.code == 200) total = pos // Server ignoriert Range: alles auf einmal
                }
            }
            out.flush()
        }
        return pos
    }

    private fun deleteAuto(a: HawashOffline.AutoDownload) {
        try {
            val storage = StoredFileHelper(ctx, null, Uri.parse(a.uri), "")
            storage.delete()
            FinishedMissionStore(ctx).deleteMission(
                FinishedMission().apply {
                    timestamp = a.time
                    this.storage = storage
                }
            )
        } catch (e: Throwable) {
            Log.w(TAG, "Alter Auto-Download konnte nicht gelöscht werden", e)
        }
        HawashOffline.invalidate()
    }

    companion object {
        private const val TAG = "HawashFavorites"

        /** Prozessweite Sperre: immer nur ein Favoriten-Download gleichzeitig. */
        private val running = java.util.concurrent.locks.ReentrantLock()
    }
}
