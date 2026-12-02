package org.fossify.messages.activities

import android.content.Intent
import app.smsmanager.SmartLaunch
import org.fossify.commons.activities.BaseSplashActivity

class SplashActivity : BaseSplashActivity() {
    override fun initActivity() {
        if (SmartLaunch.openHomeIfNotDefault(this)) return
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
