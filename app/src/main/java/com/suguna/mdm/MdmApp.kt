package com.suguna.mdm

import android.app.Application
import com.suguna.mdm.ui.Display

class MdmApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Display.start(this)
    }
}
