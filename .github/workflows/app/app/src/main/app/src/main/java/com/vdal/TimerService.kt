package com.vdal

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.service.quicksettings.TileService

class TimerService : Service() {

    companion object {
        const val WORK_MS = 20L * 60 * 1000
        const val REST_MS = 20L * 1000
        const val SNOOZE_MS = 5L * 60 * 1000
        const val CH_STATUS = "status"
        const val CH_REMIND = "remind"
        const val A_TOGGLE = "com.vdal.action.TOGGLE"
        const val A_PAUSE = "com.vdal.action.PAUSE"
        const val A_STOP = "com.vdal.action.STOP"
        const val A_SNOOZE = "com.vdal.action.SNOOZE"
        const val A_SKIP = "com.vdal.action.SKIP"
        const val A_ALARM = "com.vdal.action.ALARM"

        @Volatile var enabled = false
        @Volatile var paused = false
        @Volatile var rest = false
        @Volatile var endAt = 0L
        @Volatile var pausedLeft = 0L

        fun fmt(ms: Long): String {
            val s = Math.max(0, (ms + 999) / 1000)
            return String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60)
        }

        // Если служба была убита/перезагрузка — гасим «зависшее» состояние
        fun heal(sp: SharedPreferences) {
            if (sp.getBoolean("enabled", false) && !sp.getBoolean("paused", false)) {
                val e = sp.getLong("endAt", 0)
                if (e > 0 && e + 120000 < System.currentTimeMillis()) {
                    sp.edit().putBoolean("enabled", false).apply()
                }
            }
        }
    }

    private lateinit var am: AlarmManager
    private lateinit var nm: NotificationManager
    private lateinit var sp: SharedPreferences
    private val h = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        am = getSystemService(ALARM_SERVICE) as AlarmManager
        nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        sp = getSharedPreferences("vdal", MODE_PRIVATE)
        enabled = sp.getBoolean("enabled", false)
        paused = sp.getBoolean("paused", false)
        rest = sp.getBoolean("rest", false)
        endAt = sp.getLong("endAt", 0)
        pausedLeft = sp.getLong("pausedLeft", 0)
        val ch1 = NotificationChannel(CH_STATUS, "Таймер", NotificationManager.IMPORTANCE_LOW)
        ch1.setSound(null, null); ch1.enableVibration(false)
        val ch2 = NotificationChannel(CH_REMIND, "Напоминания", NotificationManager.IMPORTANCE_HIGH)
        ch2.setSound(null, null); ch2.enableVibration(false)
        nm.createNotificationChannel(ch1)
        nm.createNotificationChannel(ch2)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, buildStatus())
        when (intent?.action) {
            A_TOGGLE -> if (enabled) stopAll() else startWork(WORK_MS)
            A_PAUSE -> if (enabled) { if (paused) doResume() else doPause() }
            A_STOP -> stopAll()
            A_SNOOZE -> if (enabled) snooze()
            A_SKIP -> if (enabled && rest) { tone(ToneGenerator.TONE_PROP_ACK); startWork(WORK_MS) }
            A_ALARM -> if (enabled && !paused) advance()
            null -> recover()
        }
        return START_STICKY
    }

    private fun recover() {
        if (!enabled) { stopAll(); return }
        if (paused) { update(); return }
        val left = endAt - System.currentTimeMillis()
        if (left <= 0) advance() else { schedule(left); update() }
    }

    private fun advance() {
        if (!rest) enterRest()
        else { tone(ToneGenerator.TONE_PROP_ACK); vibrate(longArrayOf(0, 120)); startWork(WORK_MS) }
    }

    private fun startWork(ms: Long) {
        enabled = true; paused = false; rest = false
        endAt = System.currentTimeMillis() + ms
        cancelReminder(); save(); schedule(ms); update(); tile()
    }

    private fun enterRest() {
        rest = true
        endAt = System.currentTimeMillis() + REST_MS
        save(); schedule(REST_MS); update(); reminder()
        tone(ToneGenerator.TONE_PROP_BEEP2)
        vibrate(longArrayOf(0, 180, 120, 180))
        tile()
    }

    private fun doPause() {
        paused = true
        pausedLeft = Math.max(0, endAt - System.currentTimeMillis())
        cancelAlarm(); save(); update(); tile()
    }

    private fun doResume() {
        paused = false
        endAt = System.currentTimeMillis() + pausedLeft
        save(); schedule(pausedLeft); update(); tile()
    }

    private fun snooze() {
        if (rest) startWork(SNOOZE_MS)
        else { endAt += SNOOZE_MS; save(); schedule(endAt - System.currentTimeMillis()); update() }
    }

    private fun stopAll() {
        enabled = false; paused = false; rest = false
        save(); cancelAlarm(); cancelReminder()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(); tile()
    }

    private fun save() {
        sp.edit().putBoolean("enabled", enabled).putBoolean("paused", paused)
            .putBoolean("rest", rest).putLong("endAt", endAt)
            .putLong("pausedLeft", pausedLeft).apply()
    }

    private fun alarmPi(): PendingIntent =
        PendingIntent.getForegroundService(
            this, 100, Intent(this, TimerService::class.java).setAction(A_ALARM),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun svcPi(action: String, code: Int): PendingIntent =
        PendingIntent.getForegroundService(
            this, code, Intent(this, TimerService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun activityPi(): PendingIntent =
        PendingIntent.getActivity(
            this, 101, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )

    private fun schedule(ms: Long) {
        val pi = alarmPi()
        am.cancel(pi)
        val t = System.currentTimeMillis() + Math.max(500, ms)
        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms())
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
        else
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
    }

    private fun cancelAlarm() { am.cancel(alarmPi()) }

    private fun buildStatus(): Notification {
        val b = Notification.Builder(this, CH_STATUS)
            .setSmallIcon(R.drawable.ic_eye)
            .setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(activityPi())
        if (!enabled) {
            b.setContentTitle("Вдаль").setContentText("Выключено").setShowWhen(false)
        } else if (paused) {
            b.setContentTitle(if (rest) "Пауза · отдых" else "Пауза · фокус")
                .setContentText("Осталось " + fmt(pausedLeft)).setShowWhen(false)
            b.addAction(0, "Продолжить", svcPi(A_PAUSE, 102))
            b.addAction(0, "Выкл", svcPi(A_STOP, 103))
        } else {
            b.setWhen(endAt).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
            if (rest) {
                b.setContentTitle("Посмотрите вдаль 👀")
                    .setContentText("Объект минимум в 6 метрах")
                b.addAction(0, "+5 мин", svcPi(A_SNOOZE, 104))
                b.addAction(0, "Пропустить", svcPi(A_SKIP, 105))
                b.addAction(0, "Выкл", svcPi(A_STOP, 103))
            } else {
                b.setContentTitle("Вдаль · фокус").setContentText("До перерыва")
                b.addAction(0, "Пауза", svcPi(A_PAUSE, 102))
                b.addAction(0, "+5 мин", svcPi(A_SNOOZE, 104))
                b.addAction(0, "Выкл", svcPi(A_STOP, 103))
            }
        }
        return b.build()
    }

    private fun update() { startForeground(1, buildStatus()) }

    private fun reminder() {
        val n = Notification.Builder(this, CH_REMIND)
            .setSmallIcon(R.drawable.ic_eye)
            .setContentTitle("Посмотрите вдаль 👀")
            .setContentText("20 секунд · объект минимум в 6 метрах")
            .setWhen(endAt).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
            .setTimeoutAfter(REST_MS + 1500)
            .setAutoCancel(true)
            .setContentIntent(activityPi())
            .addAction(0, "Дочитать абзац (+5 мин)", svcPi(A_SNOOZE, 104))
            .addAction(0, "Пропустить", svcPi(A_SKIP, 105))
            .build()
        nm.notify(2, n)
    }

    private fun cancelReminder() { nm.cancel(2) }

    private fun tone(type: Int) {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 90)
            tg.startTone(type, 450)
            h.postDelayed({ try { tg.release() } catch (e: Exception) {} }, 700)
        } catch (e: Exception) {}
    }

    private fun vibrate(p: LongArray) {
        try {
            val v = getSystemService(Vibrator::class.java)
            if (v != null && v.hasVibrator()) v.vibrate(VibrationEffect.createWaveform(p, -1))
        } catch (e: Exception) {}
    }

    private fun tile() {
        try { TileService.requestListeningState(this, ComponentName(this, EyeTileService::class.java)) }
        catch (e: Exception) {}
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
