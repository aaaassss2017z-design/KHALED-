package com.tsnet.booster

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import java.io.FileInputStream
import java.util.concurrent.atomic.AtomicBoolean

class TsNetVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.tsnet.booster.START_VPN"
        const val ACTION_STOP = "com.tsnet.booster.STOP_VPN"
        const val EXTRA_ALLOWED_PACKAGE = "allowed_package"

        private const val CHANNEL_ID = "ts_net_vpn_channel"
        private const val NOTIFICATION_ID = 1001

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var activeGamePackage: String? = null
            private set
    }

    private var vpnInterface: ParcelFileDescriptor? = null
    private var drainThread: Thread? = null
    private val shouldRun = AtomicBoolean(false)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopVpn()
            return START_NOT_STICKY
        }

        val targetPackage = intent?.getStringExtra(EXTRA_ALLOWED_PACKAGE)?.trim()
        if (targetPackage.isNullOrEmpty()) {
            stopVpn()
            return START_NOT_STICKY
        }

        startForegroundNotification(targetPackage)
        startVpn(targetPackage)
        return START_STICKY
    }

    private fun startVpn(allowedPackage: String) {
        stopInternalInterfaceOnly()

        val builder = Builder()
            .setSession("TS لتحسين النت")
            .setMtu(1500)
            // واجهة نفق محلي لامتصاص حزم التطبيقات المحجوبة
            .addAddress("10.10.0.2", 32)
            .addRoute("0.0.0.0", 0)
            .addAddress("fd00:10::2", 128)
            .addRoute("::", 0)
            .addDnsServer("1.1.1.1")
            .addDnsServer("8.8.8.8")

        // استثناء اللعبة المختارة + تطبيقنا من النفق
        // النتيجة: اللعبة تتصل بالإنترنت مباشرة بأقل بنق، وباقي التطبيقات تُحجب في النفق المحلي
        val bypassPackages = listOf(
            packageName,
            allowedPackage,
            "com.google.android.gms" // مهم لتسجيل دخول الألعاب عبر جوجل بلاي
        )

        for (pkg in bypassPackages) {
            try {
                builder.addDisallowedApplication(pkg)
            } catch (_: PackageManager.NameNotFoundException) {
                // تجاهل الحزمة إذا لم تكن مثبتة
            }
        }

        vpnInterface = builder.establish()
        if (vpnInterface == null) {
            stopVpn()
            return
        }

        activeGamePackage = allowedPackage
        isRunning = true
        shouldRun.set(true)

        // خيط لقراءة وتفريغ الحزم المحجوبة حتى لا يمتلئ مخزن الواجهة الوهمية
        drainThread = Thread {
            val fd = vpnInterface?.fileDescriptor ?: return@Thread
            val input = FileInputStream(fd)
            val buffer = ByteArray(32767)
            try {
                while (shouldRun.get() && !Thread.currentThread().isInterrupted) {
                    val bytesRead = input.read(buffer)
                    if (bytesRead < 0) break
                    // تجاهل الحزم الواردة من التطبيقات المحجوبة لإيقاف استهلاكها للإنترنت
                }
            } catch (_: Exception) {
                // تم إغلاق الواجهة عند الإيقاف
            }
        }.apply {
            name = "TsNetSinkholeThread"
            start()
        }
    }

    private fun startForegroundNotification(allowedPackage: String) {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "حماية شبكة الألعاب TS",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "إبقاء عزل الإنترنت نشطاً أثناء اللعب"
            }
            manager.createNotificationChannel(channel)
        }

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, TsNetVpnService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("TS لتحسين النت نشط")
            .setContentText("الإنترنت موجّه حالياً إلى: $allowedPackage")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth) // استبدلها بأيقونة تطبيقك R.drawable.ic_stat_ts
            .setOngoing(true)
            .setContentIntent(openAppIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "إيقاف", stopIntent)
            .build()

        startForeground(NOTIFICATION_ID, notification)
    }

    private fun stopInternalInterfaceOnly() {
        shouldRun.set(false)
        drainThread?.interrupt()
        drainThread = null
        try {
            vpnInterface?.close()
        } catch (_: Exception) {
        }
        vpnInterface = null
    }

    private fun stopVpn() {
        stopInternalInterfaceOnly()
        isRunning = false
        activeGamePackage = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onRevoke() {
        // يُستدعى تلقائياً إذا ألغى المستخدم الـ VPN من إعدادات الهاتف أو فعّل VPN آخر
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopVpn()
        super.onDestroy()
    }
}
