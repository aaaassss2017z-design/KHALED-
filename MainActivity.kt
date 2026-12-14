package com.tsnet.booster

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var pendingTargetPackage: String? = null

    // نافذة النظام الرسمية لطلب موافقة المستخدم على تشغيل الـ VPN
    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && pendingTargetPackage != null) {
            launchVpnService(pendingTargetPackage!!)
        } else {
            notifyWebState(false, null)
        }
        pendingTargetPackage = null
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // طلب إذن الإشعارات على أندرويد 13+ لعرض إشعار الخدمة المستمرة
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = WebViewClient()
            addJavascriptInterface(TsNetJsBridge(), "AndroidNetBridge")
            loadUrl("file:///android_asset/index.html")
        }
        setContentView(webView)
    }

    private fun requestAndStartVpn(targetPackage: String) {
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            pendingTargetPackage = targetPackage
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            launchVpnService(targetPackage)
        }
    }

    private fun launchVpnService(targetPackage: String) {
        val intent = Intent(this, TsNetVpnService::class.java).apply {
            action = TsNetVpnService.ACTION_START
            putExtra(TsNetVpnService.EXTRA_ALLOWED_PACKAGE, targetPackage)
        }
        ContextCompat.startForegroundService(this, intent)
        notifyWebState(true, targetPackage)
    }

    private fun stopVpnService() {
        val intent = Intent(this, TsNetVpnService::class.java).apply {
            action = TsNetVpnService.ACTION_STOP
        }
        startService(intent)
        notifyWebState(false, null)
    }

    private fun notifyWebState(running: Boolean, pkg: String?) {
        val jsPkg = if (pkg != null) "\"$pkg\"" else "null"
        webView.post {
            webView.evaluateJavascript(
                "window.onNativeVpnStateChange && window.onNativeVpnStateChange($running, $jsPkg);",
                null
            )
        }
    }

    inner class TsNetJsBridge {

        // 1. جلب كل التطبيقات والألعاب المثبتة فعلياً على الجهاز
        @JavascriptInterface
        fun getInstalledApps(): String {
            val pm = packageManager
            val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            val jsonArray = JSONArray()

            for (app in apps) {
                // تجاهل تطبيقات النظام الداخلية وعرض التطبيقات التي لها أيقونة فتح فقط
                val isSystem = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                val launchIntent = pm.getLaunchIntentForPackage(app.packageName)
                if (!isSystem && launchIntent != null && app.packageName != packageName) {
                    val obj = JSONObject().apply {
                        put("name", pm.getApplicationLabel(app).toString())
                        put("packageName", app.packageName)
                    }
                    jsonArray.put(obj)
                }
            }
            return jsonArray.toString()
        }

        // 2. تشغيل وضع قفل النت عن باقي التطبيقات وتوجيهه للعبة المختارة
        @JavascriptInterface
        fun startGameOnlyVpn(targetPackage: String) {
            runOnUiThread {
                requestAndStartVpn(targetPackage)
            }
        }

        // 3. إيقاف الـ VPN وعودة الإنترنت لجميع التطبيقات
        @JavascriptInterface
        fun stopGameOnlyVpn() {
            runOnUiThread {
                stopVpnService()
            }
        }

        // 4. معرفة الحالة الحالية عند فتح التطبيق
        @JavascriptInterface
        fun isVpnActive(): Boolean = TsNetVpnService.isRunning

        // 5. فتح اللعبة المختارة مباشرة بعد التفعيل
        @JavascriptInterface
        fun launchGame(targetPackage: String): Boolean {
            val launchIntent = packageManager.getLaunchIntentForPackage(targetPackage) ?: return false
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)
            return true
        }
    }
}
