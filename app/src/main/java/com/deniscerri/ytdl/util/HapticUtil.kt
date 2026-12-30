package com.deniscerri.ytdl.util

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.preference.PreferenceManager

/**
 * Utility for providing tactile haptic feedback across the app (toggles, tabs, etc.)
 * respecting the user's `haptics_enabled` preference.
 */
object HapticUtil {
    private const val PREF_HAPTICS_ENABLED = "haptics_enabled"

    fun isHapticsEnabled(context: Context): Boolean {
        return PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(PREF_HAPTICS_ENABLED, true)
    }

    /**
     * Tactile pop for toggle switches.
     */
    @Suppress("DEPRECATION")
    fun performToggle(context: Context, view: View? = null) {
        if (!isHapticsEnabled(context)) return

        var performed = false
        if (view != null) {
            performed = view.performHapticFeedback(
                HapticFeedbackConstants.KEYBOARD_TAP,
                HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
            )
        }

        if (!performed) {
            vibratePulse(context, 16L)
        }
    }

    /**
     * Tactile tick for navigation tab changes and reselection.
     */
    @Suppress("DEPRECATION")
    fun performTabSelect(context: Context, view: View? = null) {
        if (!isHapticsEnabled(context)) return

        var performed = false
        if (view != null) {
            performed = view.performHapticFeedback(
                HapticFeedbackConstants.KEYBOARD_TAP,
                HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
            )
        }

        if (!performed) {
            vibratePulse(context, 14L)
        }
    }

    /**
     * Subtle tactile tick when scrubbing across discrete slider steps.
     */
    @Suppress("DEPRECATION")
    fun performStepTick(context: Context, view: View? = null) {
        if (!isHapticsEnabled(context)) return

        var performed = false
        if (view != null) {
            performed = view.performHapticFeedback(
                HapticFeedbackConstants.CLOCK_TICK,
                HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
            )
        }

        if (!performed) {
            vibratePulse(context, 8L)
        }
    }

    /**
     * Gentle low-amplitude tactile cue when grabbing a draggable list handle.
     */
    fun performSubtleDragPickup(context: Context, view: View? = null) {
        if (!isHapticsEnabled(context)) return
        if (vibrateSoftAmplitude(context, durationMs = 10L, amplitude = 62)) return
        @Suppress("DEPRECATION")
        view?.performHapticFeedback(
            HapticFeedbackConstants.CLOCK_TICK,
            HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
        )
    }

    /**
     * Feather-light micro-vibration when a dragged queue row crosses another slot (avoids harsh
     * keyboard-tap feel during rapid playlist glides).
     */
    fun performSubtleDragTick(context: Context, view: View? = null) {
        if (!isHapticsEnabled(context)) return
        if (vibrateSoftAmplitude(context, durationMs = 6L, amplitude = 42)) return
        @Suppress("DEPRECATION")
        view?.performHapticFeedback(
            HapticFeedbackConstants.CLOCK_TICK,
            HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
        )
    }

    private fun vibrateSoftAmplitude(context: Context, durationMs: Long, amplitude: Int): Boolean {
        return try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator != null && vibrator.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && vibrator.hasAmplitudeControl()) {
                    vibrator.vibrate(
                        VibrationEffect.createOneShot(durationMs, amplitude.coerceIn(1, 255))
                    )
                    return true
                }
            }
            false
        } catch (_: Throwable) {
            false
        }
    }

    private fun vibratePulse(context: Context, durationMs: Long) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }

            if (vibrator != null && vibrator.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(durationMs)
                }
            }
        } catch (_: Throwable) {
            // Graceful fallback if device has no vibrator or security restriction
        }
    }
}
