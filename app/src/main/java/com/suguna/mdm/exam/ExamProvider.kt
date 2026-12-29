package com.suguna.mdm.exam

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import com.suguna.mdm.core.Mode
import com.suguna.mdm.sync.Mdm

/**
 * The connection to the exam app. It may ask whether the exam rules are active, and say that the student has finished.
 * Android tells us which app is calling; only the app of the running exam gets an answer.
 *
 *   contentResolver.call(Uri.parse("content://com.suguna.mdm.exam"), "status", null, null)  ->  active, exam_id, ends_at
 *   contentResolver.call(Uri.parse("content://com.suguna.mdm.exam"), "finish", null, null)  ->  accepted
 */
class ExamProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val callers = context!!.packageManager.getPackagesForUid(Binder.getCallingUid())?.toSet().orEmpty()
        val mdm = Mdm.get(context!!)
        val decision = mdm.state.value.decision
        val exam = decision.exam?.takeIf { decision.mode == Mode.EXAM && it.packageName in callers }
        return Bundle().apply {
            when (method) {
                "status" -> {
                    putBoolean("active", exam != null && Readiness.isLockTaskActive(context!!))
                    exam?.let { putString("exam_id", it.id); putLong("ends_at", it.endsAt) }
                }
                "finish" -> putBoolean("accepted", exam != null && mdm.finishFromApp(callers))
            }
        }
    }

    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<String>?) = 0
}
