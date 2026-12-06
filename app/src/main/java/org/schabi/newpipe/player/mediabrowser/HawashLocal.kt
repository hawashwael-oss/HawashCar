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
    fun buildSource(context: Context, info: StreamInfo): MediaSource {
        return ProgressiveMediaSource.Factory(DefaultDataSource.Factory(context))
            .createMediaSource(
                MediaItem.Builder()
                    .setTag(StreamInfoTag.of(info))
                    .setUri(Uri.parse(info.url))
                    .setCustomCacheKey(info.url)
                    .build()
            )
    }
}
