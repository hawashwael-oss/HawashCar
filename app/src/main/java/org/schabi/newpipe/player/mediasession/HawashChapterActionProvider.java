package org.schabi.newpipe.player.mediasession;

import android.content.Context;
import android.os.Bundle;
import android.support.v4.media.session.PlaybackStateCompat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.ext.mediasession.MediaSessionConnector;

import org.schabi.newpipe.R;
import org.schabi.newpipe.player.mediabrowser.HawashChapters;

/**
 * Hawash Car: "Vorheriges Kapitel" / "Nächstes Kapitel" – nur sichtbar, wenn der Titel Kapitel hat.
 */
public final class HawashChapterActionProvider
        implements MediaSessionConnector.CustomActionProvider {
    private static final String ACTION_PREV = "de.hawash.car.CHAPTER_PREV";
    private static final String ACTION_NEXT = "de.hawash.car.CHAPTER_NEXT";

    private final boolean next;
    private final String label;

    public HawashChapterActionProvider(@NonNull final Context context, final boolean next) {
        this.next = next;
        this.label = context.getString(next
                ? R.string.hawash_chapter_next : R.string.hawash_chapter_prev);
    }

    @Override
    public void onCustomAction(@NonNull final Player player,
                               @NonNull final String action,
                               @Nullable final Bundle extras) {
        try {
            final long pos = player.getCurrentPosition();
            final Long target = next
                    ? HawashChapters.nextStart(pos) : HawashChapters.previousStart(pos);
            if (target != null) {
                player.seekTo(target);
            }
        } catch (final Exception ignored) {
            // ohne Kapitel oder ohne geladenen Titel einfach nichts tun
        }
    }

    @Nullable
    @Override
    public PlaybackStateCompat.CustomAction getCustomAction(@NonNull final Player player) {
        if (!HawashChapters.has()) {
            return null;
        }
        return new PlaybackStateCompat.CustomAction.Builder(
                next ? ACTION_NEXT : ACTION_PREV,
                label,
                next ? R.drawable.ic_hawash_chapter_next : R.drawable.ic_hawash_chapter_prev
        ).build();
    }
}
