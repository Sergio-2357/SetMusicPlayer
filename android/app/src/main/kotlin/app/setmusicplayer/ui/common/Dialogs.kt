package app.setmusicplayer.ui.common

import android.content.Context
import android.view.LayoutInflater
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.annotation.StringRes
import app.setmusicplayer.R
import app.setmusicplayer.databinding.DialogNameBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Small dialogs shared by the screens (centered cards on PC too). */
object Dialogs {
    /** Asks for a playlist name; [onName] gets the text as typed. */
    fun name(context: Context, @StringRes title: Int, @StringRes confirm: Int, initial: String = "", onName: (String) -> Unit) {
        val b = DialogNameBinding.inflate(LayoutInflater.from(context))
        b.name.setText(initial)
        b.name.setSelection(initial.length)
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(b.root)
            .setPositiveButton(confirm) { _, _ -> onName(b.name.text.toString()) }
            .setNegativeButton(R.string.cancel, null)
            .create()
        b.name.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) {
                onName(b.name.text.toString())
                dialog.dismiss()
                true
            } else {
                false
            }
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        b.name.requestFocus()
    }

    /** A yes/no question whose yes is destructive. */
    fun confirm(context: Context, title: String, message: String, @StringRes confirm: Int, onConfirm: () -> Unit) {
        MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(confirm) { _, _ -> onConfirm() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** One choice out of [options]; [onChoose] gets its index. */
    fun choose(context: Context, @StringRes title: Int, options: List<String>, checked: Int, onChoose: (Int) -> Unit) {
        MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setSingleChoiceItems(options.toTypedArray(), checked) { dialog, which ->
                onChoose(which)
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    fun info(context: Context, title: String, message: String) {
        MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(R.string.ok, null)
            .show()
    }
}
