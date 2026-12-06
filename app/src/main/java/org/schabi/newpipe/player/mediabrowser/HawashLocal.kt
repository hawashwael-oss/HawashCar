package org.schabi.newpipe.player.mediabrowser

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.android.exoplayer2.MediaItem
import com.google.android.exoplayer2.source.MediaSource
import com.google.android.exoplayer2.source.ProgressiveMediaSource
import com.google.android.exoplayer2.upstream.DefaultDataSource
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.player.mediaitem.StreamInfoTag
import us.shandian.giga.get.sqlite.FinishedMissionStore

/**
 * Hawash Car: heruntergeladene Dateien aus NewPipe offline abspielen.
 * Lokale Einträge erkennt man an einer file:// oder content:// URL.
 */
object HawashLocal {
    private const val TAG = "HawashLocal"

    @JvmStatic
    fun isLocal(url: String?): Boolean =
        url != null && (url.startsWith("file:") || url.startsWith("content:"))

    /** Fertige Audio- und Video-Downloads, neueste zuerst. */
    @JvmStatic
    fun downloads(context: Context): List<StreamInfoItem> {
        return try {
            FinishedMissionStore(context).loadFinishedMissions()
                .filter { m ->
                    (m.kind == 'a' || m.kind == 'v') && m.storage != null && !m.storage.isInvalid &&
                        runCatching { m.storage.existsAsFile() }.getOrDefault(false)
                }
                .mapNotNull { m ->
                    val uri = m.storage.uri ?: return@mapNotNull null
                    val name = m.storage.name ?: uri.lastPathSegment ?: "Download"
                    StreamInfoItem(
                        ServiceList.YouTube.serviceId,
                        uri.toString(),
                        name.substringBeforeLast('.'),
                        if (m.kind == 'a') StreamType.AUDIO_STREAM else StreamType.VIDEO_STREAM
                    ).apply { uploaderName = if (m.kind == 'a') "Audio · offline" else "Video · offline" }
                }
        } catch (e: Throwable) {
            Log.w(TAG, "Downloads konnten nicht gelesen werden", e)
            emptyList()
        }
    }

    /**
     * Hawash Car: ist der Titel offline vorhanden und läuft der Audio-Player (Android Auto) oder
     * gibt es kein Netz, wird eine StreamInfo ohne Netzwerkzugriff gebaut – die Datei wird dann
     * vom Resolver direkt abgespielt. Sonst null (normal streamen).
     */
    @JvmStatic
    fun offlineInfo(
        context: Context,
        serviceId: Int,
        url: String,
        title: String?,
        streamType: StreamType?,
        uploader: String?,
        thumbnails: List<org.schabi.newpipe.extractor.Image>?,
        durationSec: Long
    ): StreamInfo? {
        if (!HawashOffline.audioMode && isOnline(context)) return null
        HawashOffline.uriFor(context, url) ?: return null
        return info(serviceId, url, title, streamType).apply {
            uploader?.let { uploaderName = it }
            thumbnails?.let { this.thumbnails = it }
            if (durationSec > 0) duration = durationSec
        }
    }

    @JvmStatic
    fun isOnline(context: Context): Boolean = try {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        cm?.activeNetwork != null
    } catch (_: Throwable) {
        true
    }

    /** Minimale StreamInfo für eine lokale Datei – ohne Netzwerkzugriff. */
    @JvmStatic
    fun info(serviceId: Int, url: String, title: String?, streamType: StreamType?): StreamInfo {
        return StreamInfo(
            serviceId, url, url, streamType ?: StreamType.AUDIO_STREAM, url,
            title ?: (Uri.parse(url).lastPathSegment ?: "Download"), 0
        )
    }

    /** Medienquelle direkt aus der Datei (offline). */
    @JvmStatic
    fun buildSource(context: Context, info: StreamInfo): MediaSource = buildSource(context, info, info.url)

    /** Medienquelle aus der Datei [fileUri]; Metadaten (Titel, Kanal) kommen aus [info]. */
    @JvmStatic
    fun buildSource(context: Context, info: StreamInfo, fileUri: String): MediaSource {
        return ProgressiveMediaSource.Factory(DefaultDataSource.Factory(context))
            .createMediaSource(
                MediaItem.Builder()
                    .setTag(StreamInfoTag.of(info))
                    .setUri(Uri.parse(fileUri))
                    .setCustomCacheKey(fileUri)
                    .build()
            )
    }

    /**
     * Wählt, falls vorhanden, die Offline-Datei für den Titel [info]. Gibt null zurück, wenn
     * gestreamt werden soll.
     */
    @JvmStatic
    fun offlineSource(context: Context, info: StreamInfo): MediaSource? {
        if (isLocal(info.url)) return buildSource(context, info)
        val uri = HawashOffline.uriFor(context, info.url) ?: return null
        return buildSource(context, info, uri)
    }
}
