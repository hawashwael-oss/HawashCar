package org.schabi.newpipe.player.mediasession;

import android.content.Context;
import android.os.Bundle;
import android.support.v4.media.session.PlaybackStateCompat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.ext.mediasession.MediaSessionConnector;

import org.schabi.newpipe.R;

/**
 * Hawash Car: Sprung-Tasten "−30 s" und "+30 s" im Android-Auto-Player.
 * "Weiter"/"Zurück" bleiben für den nächsten/vorherigen Titel.
 */
public final class HawashSkipActionProvider implements MediaSessionConnector.CustomActionProvider {
    private static final long SKIP_MS = 30_000;
    private static final String ACTION_BACK = "de.hawash.car.SKIP_BACK_30";
    private static final String ACTION_FORWARD = "de.hawash.car.SKIP_FORWARD_30";

    private final boolean forward;
    private final String label;

    public HawashSkipActionProvider(@NonNull final Context context, final boolean forward) {
        this.forward = forward;
        this.label = context.getString(forward
                ? R.string.hawash_skip_forward : R.string.hawash_skip_back);
    }

    @Override
    public void onCustomAction(@NonNull final Player player,
                               @NonNull final String action,
                               @Nullable final Bundle extras) {
        try {
            long target = player.getCurrentPosition() + (forward ? SKIP_MS : -SKIP_MS);
            final long duration = player.getDuration();
            if (duration != C.TIME_UNSET && target > duration) {
                target = Math.max(0, duration - 1000);
            }
            player.seekTo(Math.max(0, target));
        } catch (final Exception ignored) {
            // nie abstürzen, nur weil gerade nichts geladen ist
        }
    }

    @Nullable
    @Override
    public PlaybackStateCompat.CustomAction getCustomAction(@NonNull final Player player) {
        return new PlaybackStateCompat.CustomAction.Builder(
                forward ? ACTION_FORWARD : ACTION_BACK,
                label,
                forward ? R.drawable.ic_hawash_forward30 : R.drawable.ic_hawash_replay30
        ).build();
    }
}
