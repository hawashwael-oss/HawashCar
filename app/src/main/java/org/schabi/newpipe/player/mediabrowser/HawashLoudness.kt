package org.schabi.newpipe.player.mediabrowser

import android.content.Context
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.util.Log
import androidx.preference.PreferenceManager
import org.schabi.newpipe.R

/**
 * Hawash Car: Lautstärke zwischen Titeln angleichen.
 *
 * NewPipe liefert keine Lautheitswerte von YouTube, deshalb arbeitet ein sanfter Kompressor an der
 * Audio-Session des Players: leise Passagen/Titel werden angehoben, laute begrenzt.
 * Lange Attack-/Release-Zeiten und ein weiches Knie vermeiden hörbares "Pumpen".
 */
object HawashLoudness {
    private const val TAG = "HawashLoudness"

    private var dynamics: Any? = null // DynamicsProcessing (API 28+)
    private var enhancer: LoudnessEnhancer? = null
    private var sessionId = 0

    @JvmStatic
    @Synchronized
    fun attach(context: Context, audioSessionId: Int) {
        if (audioSessionId <= 0) return
        if (audioSessionId == sessionId && (dynamics != null || enhancer != null)) return
        release()
        val enabled = PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(context.getString(R.string.hawash_loudness_key), true)
        if (!enabled) return
        sessionId = audioSessionId
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                dynamics = createDynamics(audioSessionId)
            } else {
                enhancer = LoudnessEnhancer(audioSessionId).apply {
                    setTargetGain(400) // +4 dB, sehr zurückhaltend
                    setEnabled(true)
                }
            }
        } catch (e: Throwable) {
            // manche Geräte erlauben keine Effekte – dann einfach ohne Angleichung
            Log.w(TAG, "Lautstärke-Angleichung nicht verfügbar", e)
            release()
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.P)
    private fun createDynamics(session: Int): DynamicsProcessing {
        val config = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_TIME_RESOLUTION,
            2, // Kanäle
            false, 0, // kein Pre-EQ
            true, 1, // ein Kompressor-Band über das ganze Spektrum
            false, 0, // kein Post-EQ
            true // Limiter
        ).build()
        val dp = DynamicsProcessing(0, session, config)
        val band = DynamicsProcessing.MbcBand(
            true,
            20000f, // Grenzfrequenz: ganzes Spektrum
            40f, // Attack (ms) – nicht zu schnell
            600f, // Release (ms) – langsam, kein Pumpen
            2.5f, // Ratio
            -26f, // Threshold (dB)
            10f, // weiches Knie (dB)
            -90f, // Noise-Gate aus
            1f, // kein Expander
            0f, // Pre-Gain
            7f // Make-up-Gain: leise Titel lauter
        )
        dp.setMbcBandAllChannelsTo(0, band)
        dp.setLimiterAllChannelsTo(
            DynamicsProcessing.Limiter(
                true, true, 0,
                1f, // Attack (ms)
                80f, // Release (ms)
                10f, // Ratio
                -1.5f, // Threshold (dB) – nichts übersteuert
                0f
            )
        )
        dp.enabled = true
        return dp
    }

    @JvmStatic
    @Synchronized
    fun release() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                (dynamics as? DynamicsProcessing)?.release()
            }
            enhancer?.release()
        } catch (_: Throwable) {
        }
        dynamics = null
        enhancer = null
        sessionId = 0
    }
}
