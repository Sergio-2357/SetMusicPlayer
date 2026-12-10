package app.setmusicplayer.ui.player

import android.content.Context
import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import app.setmusicplayer.R
import app.setmusicplayer.databinding.DialogTimerBinding
import app.setmusicplayer.ui.common.Format
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** The sleep timer dialogs (the PC page shows the same ones). */
object TimerDialog {
    val PRESETS = listOf(15, 30, 45, 60, 90)

    /** Tapping the timer button: pick minutes, or, if a timer runs, show it with cancel/change. */
    fun show(context: Context, player: PlayerRemote) {
        val state = player.state.value
        val remaining = state.timerRemainingNow()
        if (remaining == null) {
            pickMinutes(context, state.lastTimerMinutes, player::setTimer)
            return
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.sleep_timer)
            .setMessage(context.getString(R.string.timer_stops_in, Format.countdown(remaining)))
            .setNegativeButton(R.string.timer_cancel) { _, _ -> player.cancelTimer() }
            .setPositiveButton(R.string.timer_change) { _, _ -> pickMinutes(context, state.lastTimerMinutes, player::setTimer) }
            .setNeutralButton(R.string.timer_close, null)
            .show()
    }

    fun pickMinutes(context: Context, initial: Int, onMinutes: (Int) -> Unit) {
        val b = DialogTimerBinding.inflate(LayoutInflater.from(context))
        b.minutes.setText(initial.toString())
        for (minutes in PRESETS) {
            val chip = Chip(context).apply {
                text = context.getString(R.string.timer_preset, minutes)
                isCheckable = true
                isChecked = minutes == initial
                setOnClickListener { b.minutes.setText(minutes.toString()) }
            }
            b.presets.addView(chip)
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.sleep_timer)
            .setView(b.root)
            .setPositiveButton(R.string.timer_start, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            val start = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            fun valid() = b.minutes.text.toString().toIntOrNull()?.takeIf { it in 1..MAX_MINUTES }
            start.isEnabled = valid() != null
            b.minutes.addTextChangedListener(
                object : android.text.TextWatcher {
                    override fun afterTextChanged(s: android.text.Editable?) {
                        start.isEnabled = valid() != null
                        val typed = valid()
                        for (i in 0 until b.presets.childCount) {
                            (b.presets.getChildAt(i) as Chip).isChecked = PRESETS[i] == typed
                        }
                    }
                    override fun beforeTextChanged(s: CharSequence?, a: Int, c: Int, d: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, a: Int, c: Int, d: Int) = Unit
                },
            )
            start.setOnClickListener {
                valid()?.let(onMinutes)
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    const val MAX_MINUTES = 999
}
