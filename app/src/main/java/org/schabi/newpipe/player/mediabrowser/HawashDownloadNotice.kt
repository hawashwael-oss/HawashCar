package org.schabi.newpipe.player.mediabrowser

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.schabi.newpipe.R
import org.schabi.newpipe.download.DownloadActivity

/**
 * Hawash Car: Mitteilung für ★-/Playlist-Downloads – Fortschritt "x von y", Ergebnis und
 * Hinweis, wenn der Speicher voll ist. Antippen öffnet die Downloads.
 */
internal class HawashDownloadNotice(
    private val ctx: Context,
    playlistId: Long,
    private val playlistName: String
) {
    private val id = NOTIFICATION_BASE + (if (playlistId >= 0) (playlistId % 1000).toInt() + 1 else 0)

    private fun title(): String = if (playlistName.isNotBlank()) {
        ctx.getString(R.string.hawash_dl_title_playlist, playlistName)
    } else {
        ctx.getString(R.string.hawash_dl_title_favorites)
    }

    private fun builder() = NotificationCompat.Builder(ctx, ctx.getString(R.string.notification_channel_id))
        .setSmallIcon(android.R.drawable.stat_sys_download_done)
        .setContentTitle(title())
        .setOnlyAlertOnce(true)
        .setContentIntent(
            PendingIntent.getActivity(
                ctx, id, Intent(ctx, DownloadActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        )

    fun progress(index: Int, total: Int, current: String) = show(
        builder()
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentText(ctx.getString(R.string.hawash_dl_progress, index + 1, total, current))
            .setProgress(total, index, false)
            .setOngoing(true)
    )

    fun finished(done: Int, failed: Int) {
        if (done == 0 && failed == 0) {
            cancel()
            return
        }
        val text = if (failed > 0) {
            ctx.getString(R.string.hawash_dl_done_failed, done, failed)
        } else {
            ctx.getString(R.string.hawash_dl_done, done)
        }
        show(builder().setContentText(text).setAutoCancel(true))
    }

    fun allOffline(count: Int) =
        show(builder().setContentText(ctx.getString(R.string.hawash_dl_all_offline, count)).setAutoCancel(true))

    fun paused(done: Int, total: Int) =
        show(builder().setContentText(ctx.getString(R.string.hawash_dl_paused, done, total)).setAutoCancel(true))

    fun full(done: Int, missing: Int, limitReached: Boolean) {
        val text = ctx.getString(
            if (limitReached) R.string.hawash_dl_limit_full else R.string.hawash_dl_storage_full,
            done, missing
        )
        show(
            builder()
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
        )
    }

    fun noFolder() {
        val text = ctx.getString(R.string.hawash_fav_now_no_folder)
        show(
            builder()
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
        )
    }

    fun cancel() {
        try {
            NotificationManagerCompat.from(ctx).cancel(id)
        } catch (_: Throwable) {
        }
    }

    private fun show(b: NotificationCompat.Builder) {
        try {
            val nm = NotificationManagerCompat.from(ctx)
            if (nm.areNotificationsEnabled()) nm.notify(id, b.build())
        } catch (e: SecurityException) {
            Log.w(TAG, "Mitteilung nicht erlaubt", e)
        } catch (e: Throwable) {
            Log.w(TAG, "Mitteilung fehlgeschlagen", e)
        }
    }

    companion object {
        private const val TAG = "HawashDownloadNotice"
        private const val NOTIFICATION_BASE = 0x4A0000
    }
}
