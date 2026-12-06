package org.schabi.newpipe.player.mediabrowser

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import org.json.JSONArray
import org.json.JSONObject
import us.shandian.giga.get.sqlite.FinishedMissionStore
import java.io.File

/**
 * Hawash Car: welche Titel liegen schon offline vor (manuelle Downloads + nächtliche
 * ★-Favoriten-Downloads)? Wird beim Abspielen genutzt, damit vorhandene Dateien immer
 * lokal statt per Stream gespielt werden.
 */
object HawashOffline {
    private const val TAG = "HawashOffline"
    private const val PREFS = "hawash_car_autodl"
    private const val KEY_LIST = "list"
    private const val CACHE_MS = 5 * 60 * 1000L

    /** true, solange der Hintergrund-/Audio-Player läuft (Android Auto). */
    @Volatile
    @JvmStatic
    var audioMode = false

    @Volatile
    private var index: Map<String, String> = emptyMap()

    @Volatile
    private var loadedAt = 0L

    private val ytId = Regex("(?:v=|youtu\\.be/|/shorts/|/live/|/embed/)([A-Za-z0-9_-]{11})")

    /** Vergleichsschlüssel: YouTube-ID, sonst die URL selbst. */
    @JvmStatic
    fun key(url: String?): String {
        if (url == null) return ""
        return ytId.find(url)?.groupValues?.get(1) ?: url.trim()
    }

    @JvmStatic
    fun invalidate() {
        loadedAt = 0L
    }

    /** Lokale Datei-URI für die Seiten-URL [url] – oder null, wenn nicht (mehr) vorhanden. */
    @JvmStatic
    fun uriFor(context: Context, url: String?): String? {
        if (url == null || HawashLocal.isLocal(url)) return null
        return try {
            if (System.currentTimeMillis() - loadedAt > CACHE_MS) {
                index = build(context)
                loadedAt = System.currentTimeMillis()
            }
            val uri = index[key(url)] ?: return null
            if (exists(context, uri)) uri else null
        } catch (e: Throwable) {
            Log.w(TAG, "Offline-Index nicht lesbar", e)
            null
        }
    }

    private fun build(context: Context): Map<String, String> {
        val map = HashMap<String, String>()
        val missions = FinishedMissionStore(context).loadFinishedMissions()
        // Audio-Dateien haben Vorrang vor Videos
        for (m in missions.sortedBy { if (it.kind == 'a') 1 else 0 }) {
            if ((m.kind != 'a' && m.kind != 'v') || m.source.isNullOrEmpty()) continue
            val storage = m.storage ?: continue
            if (storage.isInvalid) continue
            map[key(m.source)] = runCatching { storage.uri.toString() }.getOrNull() ?: continue
        }
        return map
    }

    @JvmStatic
    fun exists(context: Context, uri: String): Boolean {
        return try {
            val u = Uri.parse(uri)
            if (u.scheme == "file") {
                File(u.path ?: return false).exists()
            } else {
                DocumentFile.fromSingleUri(context, u)?.exists() == true
            }
        } catch (_: Throwable) {
            false
        }
    }

    // region Liste der automatisch geladenen Dateien (nur diese dürfen gelöscht werden)
    data class AutoDownload(
        val key: String,
        val uri: String,
        val source: String,
        val size: Long,
        val time: Long
    )

    @JvmStatic
    fun autoDownloads(context: Context): MutableList<AutoDownload> {
        return try {
            val arr = JSONArray(
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LIST, "[]")
            )
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                AutoDownload(o.getString("k"), o.getString("u"), o.optString("s"), o.optLong("z"), o.optLong("t"))
            }.toMutableList()
        } catch (_: Throwable) {
            mutableListOf()
        }
    }

    @JvmStatic
    fun saveAutoDownloads(context: Context, list: List<AutoDownload>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("k", it.key).put("u", it.uri).put("s", it.source).put("z", it.size).put("t", it.time))
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LIST, arr.toString()).apply()
    }
    // endregion
}
