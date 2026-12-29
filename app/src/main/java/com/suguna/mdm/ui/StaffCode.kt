package com.suguna.mdm.ui

import android.app.Activity
import android.view.WindowManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.suguna.mdm.R
import com.suguna.mdm.databinding.DialogCodeBinding
import com.suguna.mdm.sync.Mdm

/** Asks for a code only staff can create. [purpose] is "exam" or "maintenance". */
fun Activity.askStaffCode(purpose: String, title: Int, accepted: () -> Unit = {}) {
    val views = DialogCodeBinding.inflate(layoutInflater)
    val dialog = MaterialAlertDialogBuilder(this).setTitle(title).setMessage(R.string.staff_code_help).setView(views.root)
        .setPositiveButton(R.string.continue_, null).setNegativeButton(R.string.cancel, null).create()
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    fun submit() {
        val button = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
        button.isEnabled = false
        Mdm.get(this).useCode(purpose, views.code.text.toString()) { result ->
            button.isEnabled = true
            when (result) {
                Mdm.CodeResult.ACCEPTED -> { dialog.dismiss(); accepted() }
                Mdm.CodeResult.WRONG -> views.codeField.error = getString(R.string.staff_code_wrong)
                Mdm.CodeResult.WAIT -> views.codeField.error = getString(R.string.staff_code_wait)
            }
        }
    }
    dialog.setOnShowListener { dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener { submit() } }
    views.code.setOnEditorActionListener { _, _, _ -> submit(); true }
    dialog.show()
}
