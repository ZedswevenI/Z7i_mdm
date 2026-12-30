package com.z7i.mdm

import android.app.Application
import com.z7i.mdm.ui.Display

class MdmApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Still starting: only BootScreen runs, and nothing that was saved can be read
        if (getSystemService(android.os.UserManager::class.java).isUserUnlocked) Display.start(this)
    }
}
