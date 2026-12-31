package com.shadowvault.app

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle

/**
 * Невидимый триггер по секретному коду набора *#*#4263#*#*.
 * Сам по себе ничего не показывает (прозрачная тема) —
 * просто перенаправляет на экран-прикрытие и исчезает.
 */
class TriggerActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val cover = ComponentName(this, CoverActivity::class.java)
        if (packageManager.getComponentEnabledSetting(cover) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
            // Older versions hid the launcher by disabling the cover activity itself.
            CoverActivity.hideIcon(this)
            packageManager.setComponentEnabledSetting(
                cover,
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                PackageManager.DONT_KILL_APP
            )
        }
        startActivity(Intent().setComponent(cover))
        finish()
    }
}
