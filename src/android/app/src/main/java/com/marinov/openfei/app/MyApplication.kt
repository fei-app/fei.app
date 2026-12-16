package com.marinov.openfei.app

import android.app.Application
import android.os.Build
import com.google.android.material.color.DynamicColors
import com.marinov.openfei.background.Notifications
import com.marinov.openfei.background.SyncScheduler
import com.marinov.openfei.data.AgendaYearReset
import com.marinov.openfei.data.DataInitializer
import com.marinov.openfei.ui.chat.ChatAudio
import com.marinov.openfei.ui.chat.ChatPresence
import com.marinov.openfei.util.WebViewHelper

class MyApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppMode.init(this)
        DataInitializer.init(this)
        ChatPresence.install(this)
        ChatAudio.init(this)
        Notifications.ensureChannels(this)
        AgendaYearReset.checkAndResetAsync(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            DynamicColors.applyToActivitiesIfAvailable(this)
        }
        WebViewHelper.ensureWebView(this)
        SyncScheduler.scheduleAll(this)
    }
}