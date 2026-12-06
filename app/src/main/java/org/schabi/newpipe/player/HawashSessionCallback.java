package org.schabi.newpipe.player;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.ResultReceiver;
import android.support.v4.media.MediaDescriptionCompat;
import android.support.v4.media.RatingCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.util.Log;

import androidx.annotation.Nullable;

import com.google.android.exoplayer2.ext.mediasession.MediaSessionConnector;

import java.lang.reflect.Field;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Hawash Car: schaltet sich vor den Callback des {@link MediaSessionConnector}.
 *
 * <p>Der Connector ignoriert "Play"/"Prepare", solange noch kein Player existiert (Kaltstart).
 * Genau dann fängt diese Klasse die Befehle ab und setzt stattdessen die gespeicherte
 * Warteschlange fort – das braucht Android Auto für "Musik automatisch starten". Alle anderen
 * Befehle werden unverändert an den Connector weitergereicht.</p>
 */
final class HawashSessionCallback extends MediaSessionCompat.Callback {
    private static final String TAG = "HawashSessionCallback";

    private final MediaSessionCompat.Callback inner;
    private final BooleanSupplier hasPlayer;
    private final Consumer<Boolean> coldResume;

    private HawashSessionCallback(final MediaSessionCompat.Callback inner,
                                  final BooleanSupplier hasPlayer,
                                  final Consumer<Boolean> coldResume) {
        this.inner = inner;
        this.hasPlayer = hasPlayer;
        this.coldResume = coldResume;
    }

    /**
     * Installiert den Wrapper. Gelingt das nicht (z. B. geänderte Bibliothek), bleibt alles wie
     * vorher – die App funktioniert dann nur ohne Autostart-Fortsetzung.
     */
    static boolean install(final MediaSessionCompat session,
                           final MediaSessionConnector connector,
                           final BooleanSupplier hasPlayer,
                           final Consumer<Boolean> coldResume) {
        try {
            MediaSessionCompat.Callback found = null;
            for (final Field f : MediaSessionConnector.class.getDeclaredFields()) {
                if (MediaSessionCompat.Callback.class.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    found = (MediaSessionCompat.Callback) f.get(connector);
                    break;
                }
            }
            if (found == null) {
                Log.w(TAG, "Connector-Callback nicht gefunden");
                return false;
            }
            session.setCallback(new HawashSessionCallback(found, hasPlayer, coldResume));
            return true;
        } catch (final Throwable e) {
            Log.w(TAG, "Wrapper konnte nicht installiert werden", e);
            return false;
        }
    }

    // region Kaltstart abfangen
    @Override
    public void onPlay() {
        if (hasPlayer.getAsBoolean()) {
            inner.onPlay();
        } else {
            coldResume.accept(true);
        }
    }

    @Override
    public void onPrepare() {
        if (hasPlayer.getAsBoolean()) {
            inner.onPrepare();
        } else {
            coldResume.accept(false);
        }
    }

    @Override
    public boolean onMediaButtonEvent(final Intent mediaButtonEvent) {
        if (hasPlayer.getAsBoolean() && inner.onMediaButtonEvent(mediaButtonEvent)) {
            return true;
        }
        // Standardbehandlung: ruft onPlay()/onPause()/... dieses Wrappers auf
        return super.onMediaButtonEvent(mediaButtonEvent);
    }
    // endregion

    // region unverändert weiterreichen
    @Override
    public void onCommand(final String command, final Bundle extras, final ResultReceiver cb) {
        inner.onCommand(command, extras, cb);
    }

    @Override
    public void onPrepareFromMediaId(final String mediaId, final Bundle extras) {
        inner.onPrepareFromMediaId(mediaId, extras);
    }

    @Override
    public void onPrepareFromSearch(final String query, final Bundle extras) {
        inner.onPrepareFromSearch(query, extras);
    }

    @Override
    public void onPrepareFromUri(final Uri uri, final Bundle extras) {
        inner.onPrepareFromUri(uri, extras);
    }

    @Override
    public void onPlayFromMediaId(final String mediaId, final Bundle extras) {
        inner.onPlayFromMediaId(mediaId, extras);
    }

    @Override
    public void onPlayFromSearch(final String query, final Bundle extras) {
        inner.onPlayFromSearch(query, extras);
    }

    @Override
    public void onPlayFromUri(final Uri uri, final Bundle extras) {
        inner.onPlayFromUri(uri, extras);
    }

    @Override
    public void onSkipToQueueItem(final long id) {
        inner.onSkipToQueueItem(id);
    }

    @Override
    public void onPause() {
        inner.onPause();
    }

    @Override
    public void onSkipToNext() {
        inner.onSkipToNext();
    }

    @Override
    public void onSkipToPrevious() {
        inner.onSkipToPrevious();
    }

    @Override
    public void onFastForward() {
        inner.onFastForward();
    }

    @Override
    public void onRewind() {
        inner.onRewind();
    }

    @Override
    public void onStop() {
        inner.onStop();
    }

    @Override
    public void onSeekTo(final long pos) {
        inner.onSeekTo(pos);
    }

    @Override
    public void onSetRating(final RatingCompat rating) {
        inner.onSetRating(rating);
    }

    @Override
    public void onSetRating(final RatingCompat rating, final Bundle extras) {
        inner.onSetRating(rating, extras);
    }

    @Override
    public void onSetPlaybackSpeed(final float speed) {
        inner.onSetPlaybackSpeed(speed);
    }

    @Override
    public void onSetCaptioningEnabled(final boolean enabled) {
        inner.onSetCaptioningEnabled(enabled);
    }

    @Override
    public void onSetRepeatMode(final int repeatMode) {
        inner.onSetRepeatMode(repeatMode);
    }

    @Override
    public void onSetShuffleMode(final int shuffleMode) {
        inner.onSetShuffleMode(shuffleMode);
    }

    @Override
    public void onCustomAction(final String action, @Nullable final Bundle extras) {
        inner.onCustomAction(action, extras);
    }

    @Override
    public void onAddQueueItem(final MediaDescriptionCompat description) {
        inner.onAddQueueItem(description);
    }

    @Override
    public void onAddQueueItem(final MediaDescriptionCompat description, final int index) {
        inner.onAddQueueItem(description, index);
    }

    @Override
    public void onRemoveQueueItem(final MediaDescriptionCompat description) {
        inner.onRemoveQueueItem(description);
    }
    // endregion
}
