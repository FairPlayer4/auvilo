package com.avlreminder.alarm

import android.content.Context
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import com.avlreminder.core.rules.Escalation
import com.avlreminder.core.rules.Signals

/**
 * The clear signal of *deutlich* (Anf. 7.39 DS2): the vibration of a full-screen alarm for
 * [Escalation.CLEAR_SIGNAL], then it is quiet. Given directly like in [AlarmService] and not by the
 * notification's channel: it counts as an alarm, so it also comes with the phone on silent, and
 * its length can change without a new channel.
 */
object ClearSignal {
    /** The occurrence of the last signal, to stop only its own. */
    @Volatile private var last: Long? = null

    fun give(context: Context, occurrenceId: Long) {
        // A full-screen alarm vibrates already; a new vibration would end its loop.
        if (AlarmService.ringing.value != null) return
        last = occurrenceId
        vibrator(context).vibrate(
            VibrationEffect.createWaveform(Signals.alarmFor(Escalation.CLEAR_SIGNAL).toLongArray(), -1),
            VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM),
        )
    }

    /** The user reacted. KRITISCH: never while a full-screen alarm rings, cancelling would silence it. */
    fun stop(context: Context, occurrenceId: Long) {
        if (last != occurrenceId) return
        last = null
        if (AlarmService.ringing.value == null) vibrator(context).cancel()
    }

    private fun vibrator(context: Context) = context.getSystemService(VibratorManager::class.java).defaultVibrator
}
