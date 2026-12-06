package org.schabi.newpipe.player.mediabrowser

import org.schabi.newpipe.extractor.stream.StreamSegment
import java.util.function.LongConsumer

/**
 * Hawash Car: Kapitel (StreamSegments) des aktuell gespielten Titels – z. B. Suren in langen
 * Koran-Aufnahmen. Wird vom Player gefüllt und von Android Auto (Menü + Tasten) genutzt.
 */
object HawashChapters {
    data class Chapter(val title: String, val startMs: Long)

    @Volatile
    private var chapters: List<Chapter> = emptyList()

    @Volatile
    private var currentIndex = -1

    @Volatile
    private var seeker: LongConsumer? = null

    /** Wird aufgerufen, wenn sich die Kapitelliste ändert (Android-Auto-Menü aktualisieren). */
    @Volatile
    @JvmStatic
    var onListChanged: Runnable? = null

    @JvmStatic
    fun update(segments: List<StreamSegment>?) {
        val list = segments.orEmpty()
            .filter { it.startTimeSeconds >= 0 }
            .sortedBy { it.startTimeSeconds }
            .map { Chapter(it.title?.trim().orEmpty().ifEmpty { "Kapitel" }, it.startTimeSeconds * 1000L) }
        val changed = list != chapters
        chapters = if (list.size >= 2) list else emptyList()
        currentIndex = -1
        if (changed) onListChanged?.run()
    }

    @JvmStatic
    fun clear() = update(null)

    @JvmStatic
    fun has(): Boolean = chapters.isNotEmpty()

    @JvmStatic
    fun list(): List<Chapter> = chapters

    /** Index des Kapitels an Position [positionMs], -1 ohne Kapitel. */
    @JvmStatic
    fun indexAt(positionMs: Long): Int {
        val c = chapters
        if (c.isEmpty()) return -1
        var idx = 0
        for (i in c.indices) {
            if (c[i].startMs <= positionMs) idx = i else break
        }
        return idx
    }

    /** Merkt sich das aktuelle Kapitel; gibt true zurück, wenn es sich geändert hat. */
    @JvmStatic
    fun updatePosition(positionMs: Long): Boolean {
        val idx = indexAt(positionMs)
        if (idx == currentIndex) return false
        currentIndex = idx
        return true
    }

    @JvmStatic
    fun currentTitle(positionMs: Long): String? = chapters.getOrNull(indexAt(positionMs))?.title

    /** Ziel für "Nächstes Kapitel"; null, wenn es keins mehr gibt. */
    @JvmStatic
    fun nextStart(positionMs: Long): Long? = chapters.getOrNull(indexAt(positionMs) + 1)?.startMs

    /** Ziel für "Vorheriges Kapitel": in den ersten 3 s an den Anfang des vorigen, sonst des aktuellen. */
    @JvmStatic
    fun previousStart(positionMs: Long): Long? {
        val idx = indexAt(positionMs)
        if (idx < 0) return null
        val cur = chapters[idx]
        return if (positionMs - cur.startMs > 3000 || idx == 0) cur.startMs else chapters[idx - 1].startMs
    }

    @JvmStatic
    fun setSeeker(s: LongConsumer?) {
        seeker = s
    }

    @JvmStatic
    fun seekTo(ms: Long): Boolean {
        val s = seeker ?: return false
        s.accept(ms)
        return true
    }

    @JvmStatic
    fun formatTime(ms: Long): String {
        val total = ms / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }
}
