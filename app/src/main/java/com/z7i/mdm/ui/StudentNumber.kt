package com.z7i.mdm.ui

import android.app.Activity
import android.app.AlertDialog
import android.text.InputFilter
import android.text.InputType
import android.view.WindowManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.z7i.mdm.R
import com.z7i.mdm.databinding.DialogCodeBinding
import com.z7i.mdm.sync.Mdm

/** On a tablet without a student: type the enrolment number (digits only), see the name, confirm. The server decides whether it is allowed. */
fun Activity.askStudent() {
    val mdm = Mdm.get(this)
    val views = DialogCodeBinding.inflate(layoutInflater)
    views.codeField.hint = getString(R.string.student_number)
    views.code.inputType = InputType.TYPE_CLASS_NUMBER
    views.code.filters = arrayOf(InputFilter.LengthFilter(20), InputFilter { typed, from, to, _, _, _ -> typed.subSequence(from, to).filter(Char::isDigit) })
    val dialog = MaterialAlertDialogBuilder(this).setTitle(R.string.student_enter).setView(views.root)
        .setPositiveButton(R.string.continue_, null).setNegativeButton(R.string.cancel, null).create()
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)

    fun ask(number: String, confirm: Boolean, answered: (Pair<String, String>) -> Unit) {
        val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        button.isEnabled = false
        views.codeField.error = null
        mdm.student(number, confirm) { student, problem ->
            if (isDestroyed) return@student
            button.isEnabled = true
            if (student != null) answered(student) else views.codeField.error = problem?.ifEmpty { getString(R.string.student_offline) }
        }
    }
    fun submit() {
        val number = views.code.text.toString().trim()
        if (number.isEmpty()) return
        ask(number, false) { (name, found) ->
            MaterialAlertDialogBuilder(this).setTitle(R.string.student_confirm).setMessage("$name\n$found")
                .setNegativeButton(R.string.student_no, null)
                .setPositiveButton(R.string.student_yes) { _, _ -> ask(number, true) { dialog.dismiss() } }.show()
        }
    }
    dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { submit() } }
    views.code.setOnEditorActionListener { _, _, _ -> submit(); true }
    dialog.show()
}
