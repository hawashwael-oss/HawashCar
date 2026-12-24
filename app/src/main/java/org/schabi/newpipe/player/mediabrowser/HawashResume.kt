package org.schabi.newpipe.player.mediabrowser

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.player.playqueue.PlayQueue
import org.schabi.newpipe.player.playqueue.SinglePlayQueue
import org.schabi.newpipe.util.image.ImageStrategy

/**
 * Hawash Car: merkt sich die aktuelle Warteschlange (Seiten-URLs, nicht die ablaufenden
 * Stream-URLs), den Index und die Position, damit nach einem Kaltstart – z. B. wenn Android Auto
 * "Musik automatisch starten" auslöst – genau dort weitergespielt werden kann.
 */
object HawashResume {
    private const val TAG = "HawashResume"
    private const val PREFS = "hawash_car_resume"
    private const val KEY_QUEUE = "queue"
    private const val KEY_INDEX = "index"
    private const val KEY_POSITION = "position"
    private const val KEY_TIME = "time"
    private const val BEFORE = 50
    private const val AFTER = 150

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // Merkt sich, welche Warteschlange zuletzt komplett gespeichert wurde. Ist sie unverändert,
    // wird nur noch die Position geschrieben (NewPipe speichert den Fortschritt ab 0.29.4 jede
    // Sekunde – die ganze Liste jedes Mal neu zu schreiben wäre unnötige Last).
    @Volatile
    private var lastSignature = 0

    @JvmStatic
    fun save(context: Context, queue: PlayQueue?, positionMs: Long) {
        try {
            if (queue == null) return
            val streams = queue.streams
            val index = queue.index
            if (streams.isEmpty() || index < 0 || index >= streams.size) return
            val from = maxOf(0, index - BEFORE)
            val to = minOf(streams.size, index + AFTER + 1)
            val signature = arrayOf(
                System.identityHashCode(queue), streams.size, index, streams[from].url, streams[to - 1].url
            ).contentHashCode()
            if (signature == lastSignature && hasSaved(context)) {
                prefs(context).edit()
                    .putLong(KEY_POSITION, maxOf(0L, positionMs))
                    .putLong(KEY_TIME, System.currentTimeMillis())
                    .apply()
                return
            }
            val arr = JSONArray()
            for (i in from until to) {
                val item = streams[i]
                arr.put(
                    JSONObject()
                        .put("s", item.serviceId)
                        .put("u", item.url)
                        .put("t", item.title)
                        .put("a", item.uploader)
                        .put("d", item.duration)
                        .put("y", item.streamType.name)
                        .put("i", ImageStrategy.choosePreferredImage(item.thumbnails) ?: "")
                )
            }
            prefs(context).edit()
                .putString(KEY_QUEUE, arr.toString())
                .putInt(KEY_INDEX, index - from)
                .putLong(KEY_POSITION, maxOf(0L, positionMs))
                .putLong(KEY_TIME, System.currentTimeMillis())
                .apply()
            lastSignature = signature
        } catch (e: Throwable) {
            Log.w(TAG, "Warteschlange konnte nicht gespeichert werden", e)
        }
    }

    @JvmStatic
    fun hasSaved(context: Context): Boolean = prefs(context).getString(KEY_QUEUE, null) != null

    /** Titel und Kanal des zuletzt gespielten Titels (für "Weiterhören"). */
    @JvmStatic
    fun current(context: Context): StreamInfoItem? {
        val items = load(context) ?: return null
        val index = prefs(context).getInt(KEY_INDEX, 0)
        return items.getOrNull(index)
    }

    /** Baut die gespeicherte Warteschlange neu auf – Stream-URLs werden beim Abspielen frisch geholt. */
    @JvmStatic
    fun restore(context: Context): PlayQueue? {
        return try {
            val items = load(context) ?: return null
            val p = prefs(context)
            val index = p.getInt(KEY_INDEX, 0).coerceIn(0, items.size - 1)
            val queue = SinglePlayQueue(items, index)
            queue.setRecovery(index, p.getLong(KEY_POSITION, 0L))
            queue
        } catch (e: Throwable) {
            Log.w(TAG, "Warteschlange konnte nicht wiederhergestellt werden", e)
            null
        }
    }

    private fun load(context: Context): List<StreamInfoItem>? {
        return try {
            val json = prefs(context).getString(KEY_QUEUE, null) ?: return null
            val arr = JSONArray(json)
            val list = ArrayList<StreamInfoItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val type = try {
                    StreamType.valueOf(o.optString("y", StreamType.VIDEO_STREAM.name))
                } catch (_: IllegalArgumentException) {
                    StreamType.VIDEO_STREAM
                }
                val item = StreamInfoItem(o.getInt("s"), o.getString("u"), o.optString("t"), type)
                item.uploaderName = o.optString("a")
                item.duration = o.optLong("d", -1)
                val thumb = o.optString("i")
                if (thumb.isNotEmpty()) {
                    item.thumbnails = listOf(
                        Image(thumb, Image.HEIGHT_UNKNOWN, Image.WIDTH_UNKNOWN, Image.ResolutionLevel.UNKNOWN)
                    )
                }
                list.add(item)
            }
            list.ifEmpty { null }
        } catch (e: Throwable) {
            Log.w(TAG, "Gespeicherte Warteschlange ist beschädigt", e)
            null
        }
    }
}
