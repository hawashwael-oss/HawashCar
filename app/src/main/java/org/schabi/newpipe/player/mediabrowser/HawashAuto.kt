package org.schabi.newpipe.player.mediabrowser

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration

/**
 * Hawash Car: erkennt, ob gerade Android Auto die Wiedergabe steuert.
 * Android Auto schaltet das Handy in den Auto-Modus; zusätzlich merken wir uns,
 * ob sich Android Auto (gearhead) mit dem MediaBrowser verbunden hat.
 */
object HawashAuto {
    private const val GEARHEAD = "com.google.android.projection.gearhead"

    @Volatile
    private var autoConnected = false

    @JvmStatic
    fun onClientConnected(packageName: String) {
        if (packageName == GEARHEAD) autoConnected = true
    }

    @JvmStatic
    fun onServiceDestroyed() {
        autoConnected = false
    }

    @JvmStatic
    fun isActive(context: Context, audioPlayer: Boolean): Boolean {
        val carMode = try {
            context.getSystemService(UiModeManager::class.java)?.currentModeType ==
                Configuration.UI_MODE_TYPE_CAR
        } catch (_: Exception) {
            false
        }
        return carMode || (autoConnected && audioPlayer)
    }
}
