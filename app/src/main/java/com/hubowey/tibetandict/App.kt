package com.hubowey.tibetandict

import android.app.Application
import android.content.Context
import com.hubowey.tibetandict.util.AppLocale

/**
 * Pins the application-wide resources to the language chosen in the app, so
 * manifest labels, services, providers and any code using applicationContext
 * stay consistent with the visible UI.
 */
class App : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(AppLocale.wrap(base))
    }
}
