package com.z7i.mdm.ui

import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import androidx.appcompat.app.AlertDialog
import androidx.core.view.children
import com.z7i.mdm.R
import com.z7i.mdm.databinding.DialogCodeBinding

/** The digits are on the screen itself. The keyboard stays away, so typing never waits for it. */
fun DialogCodeBinding.useNumberPad(dialog: AlertDialog) {
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
    code.showSoftInputOnFocus = false
    for (key in pad.children.flatMap { (it as ViewGroup).children }.filterIsInstance<Button>()) key.setOnClickListener {
        codeField.error = null
        if (key.id == R.id.erase) code.text?.run { if (isNotEmpty()) delete(length - 1, length) } else code.append(key.text)
    }
}
