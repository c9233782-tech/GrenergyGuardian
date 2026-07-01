package com.guardian.grenergy.alert

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.guardian.grenergy.Prefs
import com.guardian.grenergy.R
import com.guardian.grenergy.evidence.Incident
import com.guardian.grenergy.ui.MainActivity

/** Fires the driver-facing alarm (notification + sound + vibration) and an optional SMS. */
class Alerter(private val context: Context) {

    companion object {
        const val ALARM_CHANNEL = "shutdown_alarm"
        const val STATUS_CHANNEL = "guardian_status"
        const val STATUS_NOTIF_ID = 1
        private const val ALARM_NOTIF_ID = 2
    }

    fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java)

        val alarm = NotificationChannel(
            ALARM_CHANNEL, "Shutdown alarm", NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Fires when the battery is cut while the vehicle is moving"
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 600, 200, 600, 200, 600)
            val alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            setSound(alarmUri, AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
        }
        val status = NotificationChannel(
            STATUS_CHANNEL, "Guardian running", NotificationManager.IMPORTANCE_LOW
        ).apply { description = "Ongoing monitoring notification" }

        nm.createNotificationChannel(alarm)
        nm.createNotificationChannel(status)
    }

    /** The persistent low-priority notification that keeps the foreground service alive. */
    fun statusNotification(text: String) =
        NotificationCompat.Builder(context, STATUS_CHANNEL)
            .setSmallIcon(R.drawable.ic_shield)
            .setContentTitle(context.getString(R.string.notif_watching))
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openAppIntent())
            .build()

    @SuppressLint("MissingPermission")
    fun raiseShutdownAlarm(incident: Incident) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            == PackageManager.PERMISSION_GRANTED
        ) {
            val notif = NotificationCompat.Builder(context, ALARM_CHANNEL)
                .setSmallIcon(R.drawable.ic_shield)
                .setContentTitle(context.getString(R.string.alarm_cut_title))
                .setContentText(incident.reason)
                .setStyle(NotificationCompat.BigTextStyle().bigText(
                    "${incident.reason}\nSpeed: ${"%.1f".format(incident.movingKmh)} km/h\n" +
                    "Time: ${incident.isoTime}\nEvidence saved."))
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setAutoCancel(true)
                .setContentIntent(openAppIntent())
                .build()
            context.getSystemService(NotificationManager::class.java)
                .notify(ALARM_NOTIF_ID, notif)
        }
        maybeSendSms(incident)
    }

    /** Defense-mode alarm: the BLE slot was likely taken by another device. */
    @SuppressLint("MissingPermission")
    fun raiseIntrusionAlarm(reason: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            == PackageManager.PERMISSION_GRANTED
        ) {
            val notif = NotificationCompat.Builder(context, ALARM_CHANNEL)
                .setSmallIcon(R.drawable.ic_shield)
                .setContentTitle(context.getString(R.string.alarm_intrusion_title))
                .setContentText(reason)
                .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setAutoCancel(true)
                .setContentIntent(openAppIntent())
                .build()
            context.getSystemService(NotificationManager::class.java).notify(3, notif)
        }
    }

    @SuppressLint("MissingPermission")
    private fun maybeSendSms(incident: Incident) {
        val prefs = Prefs(context)
        if (!prefs.smsEnabled) return
        val number = prefs.alertPhone?.takeIf { it.isNotBlank() } ?: return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS)
            != PackageManager.PERMISSION_GRANTED) return

        val loc = if (incident.latitude != null)
            "https://maps.google.com/?q=${incident.latitude},${incident.longitude}" else "location n/a"
        val msg = "GUARDIAN ALERT: battery cut while moving " +
            "(${"%.0f".format(incident.movingKmh)} km/h) at ${incident.isoTime}. $loc"

        val sms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            context.getSystemService(android.telephony.SmsManager::class.java)
        else @Suppress("DEPRECATION") android.telephony.SmsManager.getDefault()
        runCatching {
            val parts = sms.divideMessage(msg)
            sms.sendMultipartTextMessage(number, null, parts, null, null)
        }
    }

    private fun openAppIntent(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        return PendingIntent.getActivity(context, 0, intent, flags)
    }
}
