package com.vdal

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.TextView

class MainActivity : Activity() {

    private val h = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { refresh(); h.postDelayed(this, 500) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        findViewById<Button>(R.id.toggleBtn).setOnClickListener {
            val i = Intent(this, TimerService::class.java).setAction(TimerService.A_TOGGLE)
            startForegroundService(i)
            h.postDelayed({ refresh() }, 300)
        }

        findViewById<Button>(R.id.batteryBtn).setOnClickListener {
            try {
                startActivity(Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                ))
            } catch (e: Exception) {
                try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                catch (e2: Exception) {}
            }
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7)
    }

    override fun onResume() { super.onResume(); h.post(tick) }
    override fun onPause() { super.onPause(); h.removeCallbacks(tick) }

    private fun refresh() {
        val sp = getSharedPreferences("vdal", MODE_PRIVATE)
        TimerService.heal(sp)
        val on = sp.getBoolean("enabled", false)
        val paused = sp.getBoolean("paused", false)
        val rest = sp.getBoolean("rest", false)
        val endAt = sp.getLong("endAt", 0)
        val now = System.currentTimeMillis()
        val status = findViewById<TextView>(R.id.statusText)
        val btn = findViewById<Button>(R.id.toggleBtn)
        btn.text = if (on) "Выключить" else "Включить"
        status.text = when {
            !on -> "Выключено"
            paused -> "Пауза · осталось " + TimerService.fmt(sp.getLong("pausedLeft", 0))
            rest -> "Смотрите вдаль · " + Math.max(0, (endAt - now + 999) / 1000) + " с"
            else -> "До перерыва " + TimerService.fmt(endAt - now)
        }
    }
}
