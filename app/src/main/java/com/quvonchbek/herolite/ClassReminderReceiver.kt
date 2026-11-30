package com.quvonchbek.herolite

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.Calendar

class ClassReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val subject = intent.getStringExtra(EXTRA_SUBJECT) ?: "Upcoming Class"
        val room = intent.getStringExtra(EXTRA_ROOM) ?: ""
        val timeStr = intent.getStringExtra(EXTRA_TIME) ?: ""
        val riskNote = intent.getStringExtra(EXTRA_RISK) ?: ""

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureChannel(nm)

        val openScannerIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("open_tab", 2) // Open Scanner directly
        }
        val contentPi = PendingIntent.getActivity(
            context,
            intent.getIntExtra(EXTRA_REQ_CODE, 100),
            openScannerIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val bodyText = buildString {
            append("🕒 $timeStr • 📍 $room")
            if (riskNote.isNotBlank()) append("\n$riskNote")
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("⏰ Class in 15m: $subject")
            .setContentText(bodyText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(contentPi)
            .build()

        nm.notify(intent.getIntExtra(EXTRA_REQ_CODE, 100), notification)
    }

    companion object {
        const val CHANNEL_ID = "hero_class_reminders"
        const val EXTRA_SUBJECT = "extra_subject"
        const val EXTRA_ROOM = "extra_room"
        const val EXTRA_TIME = "extra_time"
        const val EXTRA_RISK = "extra_risk"
        const val EXTRA_REQ_CODE = "extra_req_code"

        fun ensureChannel(nm: NotificationManager) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "Hero Class & Attendance Reminders",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "15-minute offline notifications before lectures and critical labs"
                    enableVibration(true)
                }
                nm.createNotificationChannel(ch)
            }
        }

        fun scheduleWeeklyClassReminders(context: Context, manager: HeroAccountManager) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val cfg = manager.getSettings()
            val sessions = manager.getScheduleSessions()
            val standings = manager.getCourseStandings().associateBy { it.subjectId }

            // Group sessions into distinct start-of-block events per weekday (e.g. 08:30 or 10:30)
            val seenBlocks = mutableSetOf<String>()
            var reqCode = 5000

            // Cancel previous slots first
            for (c in 5000..5040) {
                val cancelIntent = Intent(context, ClassReminderReceiver::class.java)
                val pi = PendingIntent.getBroadcast(
                    context, c, cancelIntent,
                    PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
                )
                if (pi != null) am.cancel(pi)
            }

            if (!cfg.classRemindersEnabled) return

            // Deduplicate consecutive hours of same course/day -> remind 15m before block starts
            val grouped = sessions.groupBy { "${it.dayIndex}_${it.subjectId}" }
            for ((_, group) in grouped) {
                val first = group.minByOrNull { it.timeStr } ?: continue
                val key = "${first.dayIndex}_${first.timeStr.take(5)}"
                if (!seenBlocks.add(key)) continue

                val parts = first.timeStr.substringBefore(" -").trim().split(":")
                val hr = parts.getOrNull(0)?.toIntOrNull() ?: continue
                val min = parts.getOrNull(1)?.toIntOrNull() ?: continue

                val cal = Calendar.getInstance().apply {
                    set(Calendar.DAY_OF_WEEK, first.dayIndex)
                    set(Calendar.HOUR_OF_DAY, hr)
                    set(Calendar.MINUTE, min)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                    add(Calendar.MINUTE, -15)
                    if (timeInMillis <= System.currentTimeMillis()) {
                        add(Calendar.WEEK_OF_YEAR, 1)
                    }
                }

                val st = standings[first.subjectId]
                val risk = if (st != null && st.availableAbsences <= 3) {
                    "🚨 DO NOT SKIP: Only ${st.availableAbsences}h absences left!"
                } else if (st != null) {
                    "Buffer: ${st.availableAbsences}h left • Tap to open QR Scanner"
                } else ""

                val code = reqCode++
                val intent = Intent(context, ClassReminderReceiver::class.java).apply {
                    putExtra(EXTRA_SUBJECT, first.subject)
                    putExtra(EXTRA_ROOM, first.room)
                    putExtra(EXTRA_TIME, first.timeStr)
                    putExtra(EXTRA_RISK, risk)
                    putExtra(EXTRA_REQ_CODE, code)
                }
                val pi = PendingIntent.getBroadcast(
                    context, code, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                am.setRepeating(
                    AlarmManager.RTC_WAKEUP,
                    cal.timeInMillis,
                    AlarmManager.INTERVAL_DAY * 7,
                    pi
                )
            }
        }
    }
}
