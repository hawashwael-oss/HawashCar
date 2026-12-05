package org.schabi.newpipe.player.mediabrowser

import android.app.Activity
import android.app.SearchManager
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.disposables.Disposable
import io.reactivex.rxjava3.schedulers.Schedulers
import org.schabi.newpipe.R
import org.schabi.newpipe.util.NavigationHelper

/**
 * Hawash Car: unsichtbare Activity für "android.media.action.MEDIA_PLAY_FROM_SEARCH"
 * (Google Assistant / Gemini am Handy). Sucht, startet die Hintergrund-Wiedergabe und schließt
 * sich wieder. Sie bleibt offen, bis die Suche fertig ist, damit Android den Player-Dienst
 * aus dem Vordergrund starten darf (auch wenn die App vorher geschlossen war).
 */
class HawashVoiceActivity : Activity() {
    private var disposable: Disposable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action != MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) {
            finish()
            return
        }
        val query = intent.getStringExtra(SearchManager.QUERY)
        disposable = HawashVoiceSearch.buildQueue(this, query)
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe(
                { queue ->
                    NavigationHelper.playOnBackgroundPlayer(this, queue, true)
                    finish()
                },
                { e ->
                    Log.e(TAG, "Sprachsuche fehlgeschlagen: $e")
                    val msg = if (e is HawashVoiceSearch.NoResultsException) {
                        getString(R.string.hawash_voice_no_results, e.query)
                    } else {
                        getString(R.string.hawash_voice_error)
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    finish()
                }
            )
    }

    override fun onDestroy() {
        disposable?.dispose()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "HawashVoiceActivity"
    }
}
