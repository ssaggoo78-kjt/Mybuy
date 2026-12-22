package com.whatdidibuy.app

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var db: PurchaseDbHelper
    private var pendingSharedText: String? = null

    private val updateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            runOnUiThread {
                webView.evaluateJavascript("if(window.onNativeDataChanged) window.onNativeDataChanged();", null)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = PurchaseDbHelper(this)
        handleShareIntent(intent)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    deliverPendingShare()
                }
            }
            addJavascriptInterface(AndroidBridge(), "AndroidBridge")
        }
        setContentView(webView)
        webView.loadUrl("file:///android_asset/app.html")
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
        deliverPendingShare()
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter(ShoppingNotificationListener.ACTION_PURCHASE_UPDATED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(updateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(updateReceiver, filter)
        }
        webView.evaluateJavascript("if(window.onNativeDataChanged) window.onNativeDataChanged();", null)
    }

    override fun onPause() {
        super.onPause()
        try {
            unregisterReceiver(updateReceiver)
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        db.close()
        super.onDestroy()
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
            val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            val combined = listOf(subject, text).filter { it.isNotBlank() }.joinToString(" ").trim()
            if (combined.isNotBlank()) {
                pendingSharedText = combined
            }
        }
    }

    private fun deliverPendingShare() {
        val txt = pendingSharedText ?: return
        pendingSharedText = null
        val escaped = JSONObject.quote(txt)
        webView.evaluateJavascript("if(window.onSharedFromApp) window.onSharedFromApp($escaped);", null)
    }

    private fun isNotifAccessGranted(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        return enabled.contains(packageName)
    }

    inner class AndroidBridge {

        @JavascriptInterface
        fun getPurchases(q: String, region: String, delivery: String, favOnly: Boolean, sort: String): String {
            return db.queryPurchasesJson(q, region, delivery, favOnly, sort)
        }

        @JavascriptInterface
        fun getStats(): String = db.getStatsJson()

        @JavascriptInterface
        fun savePurchase(jsonStr: String): String {
            return try {
                val obj = JSONObject(jsonStr)
                val id = db.upsertFromJson(obj)
                JSONObject().put("ok", id > 0).put("id", id).toString()
            } catch (e: Exception) {
                JSONObject().put("ok", false).put("error", e.message ?: "저장 실패").toString()
            }
        }

        @JavascriptInterface
        fun patchPurchase(id: Long, status: String, isFav: Int): String {
            val ok = db.patchFields(id, status.ifBlank { null }, if (isFav >= 0) isFav else null)
            return JSONObject().put("ok", ok).toString()
        }

        @JavascriptInterface
        fun deletePurchase(id: Long): String {
            return JSONObject().put("ok", db.deleteById(id)).toString()
        }

        @JavascriptInterface
        fun getNotifStatus(): String {
            val prefs = getSharedPreferences("buybox_prefs", MODE_PRIVATE)
            return JSONObject()
                .put("permission_granted", isNotifAccessGranted())
                .put("enabled", prefs.getBoolean("auto_notif_enabled", true))
                .toString()
        }

        @JavascriptInterface
        fun setNotifEnabled(enabled: Boolean) {
            getSharedPreferences("buybox_prefs", MODE_PRIVATE)
                .edit()
                .putBoolean("auto_notif_enabled", enabled)
                .apply()
        }

        @JavascriptInterface
        fun openNotifSettings() {
            runOnUiThread {
                try {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    Toast.makeText(
                        this@MainActivity,
                        "'내가 뭘 샀지?' 스위치를 켜주세요!",
                        Toast.LENGTH_LONG
                    ).show()
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "설정 > 알림 접근 권한에서 켜주세요.", Toast.LENGTH_LONG).show()
                }
            }
        }

        @JavascriptInterface
        fun openOrderImporter(mallKey: String) {
            runOnUiThread {
                val it = Intent(this@MainActivity, OrderImporterActivity::class.java)
                it.putExtra(OrderImporterActivity.EXTRA_MALL_KEY, mallKey)
                startActivity(it)
            }
        }

        @JavascriptInterface
        fun openExternalUrl(url: String) {
            if (url.isBlank()) return
            runOnUiThread {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "링크를 열 수 없습니다.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
