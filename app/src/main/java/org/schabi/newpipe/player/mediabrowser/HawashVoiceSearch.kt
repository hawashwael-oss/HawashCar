package org.schabi.newpipe.player.mediabrowser

import android.content.Context
import io.reactivex.rxjava3.core.Single
import org.schabi.newpipe.NewPipeDatabase
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.player.playqueue.PlayQueue
import org.schabi.newpipe.player.playqueue.SinglePlayQueue
import org.schabi.newpipe.util.ExtractorHelper

/**
 * Hawash Car: Sprachsteuerung ("Spiel <Begriff> auf Hawash Car").
 *
 * - Mit Suchbegriff: normale YouTube-Suche, erstes Ergebnis sofort, weitere ~20 als Warteschlange.
 * - Ohne Suchbegriff: Verlauf fortsetzen (zuletzt gespieltes zuerst).
 */
object HawashVoiceSearch {
    private const val QUEUE_SIZE = 21
    private const val HISTORY_SIZE = 50

    /** Kein Treffer bzw. kein Verlauf vorhanden. */
    class NoResultsException(val query: String) : Exception("Keine Treffer für \"$query\"")

    @JvmStatic
    fun buildQueue(context: Context, query: String?): Single<PlayQueue> {
        val q = query?.trim().orEmpty()
        return if (q.isEmpty()) resumeHistory(context) else search(q)
    }

    private fun search(query: String): Single<PlayQueue> {
        val serviceId = ServiceList.YouTube.serviceId
        return ExtractorHelper.searchFor(
            serviceId,
            query,
            listOf(YoutubeSearchQueryHandlerFactory.VIDEOS),
            ""
        ).map { info ->
            val items = info.relatedItems.filterIsInstance<StreamInfoItem>().take(QUEUE_SIZE)
            if (items.isEmpty()) throw NoResultsException(query)
            SinglePlayQueue(items, 0) as PlayQueue
        }
    }

    private fun resumeHistory(context: Context): Single<PlayQueue> {
        return NewPipeDatabase.getInstance(context).streamHistoryDAO().history
            .firstOrError()
            .map { entries ->
                val items = entries
                    .distinctBy { it.streamId }
                    .take(HISTORY_SIZE)
                    .map { it.toStreamInfoItem() }
                if (items.isEmpty()) throw NoResultsException("")
                SinglePlayQueue(items, 0) as PlayQueue
            }
    }
}
