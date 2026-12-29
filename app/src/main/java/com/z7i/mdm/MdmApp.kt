package com.z7i.mdm

import android.app.Application
import com.z7i.mdm.ui.Display

class MdmApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Display.start(this)
    }
}
