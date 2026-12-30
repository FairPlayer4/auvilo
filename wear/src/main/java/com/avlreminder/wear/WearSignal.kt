package com.avlreminder.wear

import android.app.NotificationManager
import android.content.Context
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import android.provider.Settings
import com.avlreminder.core.usecases.WatchSignal

/**
 * The vibration for a ringing reminder (Anf. 7.39 UV1, design.md 17). Only that: title and buttons
 * are on the mirrored copy of the phone's notification. It counts as an alarm, so the copy's own
 * short vibration does not replace it; therefore "Nicht stören" and the theatre mode of the watch
 * are asked here, no channel does it.
 */
object WearSignal {
    /** The occurrence of the last signal, to stop only its own. */
    @Volatile private var last: Long? = null

    fun give(context: Context, signal: WatchSignal) {
        if (!signal.evenInDnd && isQuiet(context)) return
        last = signal.occurrenceId
        vibrator(context).vibrate(
            VibrationEffect.createWaveform(signal.pattern.toLongArray(), -1),
            VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM),
        )
    }

    /** The user reacted, on the phone or on the copy. */
    fun stop(context: Context, occurrenceId: Long) {
        if (last != occurrenceId) return
        last = null
        vibrator(context).cancel()
    }

    private fun isQuiet(context: Context): Boolean {
        val filter = context.getSystemService(NotificationManager::class.java).currentInterruptionFilter
        val dnd = filter != NotificationManager.INTERRUPTION_FILTER_ALL && filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        return dnd || theatre(context)
    }

    /** Not a public setting: a watch that does not let us read it counts as not in theatre mode. */
    private fun theatre(context: Context): Boolean =
        runCatching { Settings.Global.getInt(context.contentResolver, THEATRE_MODE, 0) == 1 }.getOrDefault(false)

    internal const val THEATRE_MODE = "theater_mode_on"

    private fun vibrator(context: Context) = context.getSystemService(VibratorManager::class.java).defaultVibrator
}
