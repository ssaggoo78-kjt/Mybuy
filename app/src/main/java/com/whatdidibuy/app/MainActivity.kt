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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var db: PurchaseDbHelper
    private var pendingSharedText: String? = null
    private var pendingCsvJson: String? = null

    // 엑셀(CSV) 내보내기: 저장 위치 선택(SAF) — Android 10+ 추가 권한 불필요
    private val csvSaveLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) writeCsvToUri(uri)
    }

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

    // ---------------------------------------------------------------------
    // 엑셀(CSV) 다운로드: UTF-8 BOM 포함이라 Windows/Mac 엑셀에서 한글 깨짐 없음
    // ---------------------------------------------------------------------
    private fun writeCsvToUri(uri: Uri) {
        val json = pendingCsvJson
        pendingCsvJson = null
        if (json == null) return
        try {
            val arr = JSONArray(json)
            val sb = StringBuilder()
            sb.append(
                csvRow(
                    listOf(
                        "번호", "구매일", "상품명", "별칭", "쇼핑몰", "구분", "카테고리",
                        "금액", "통화", "원화환산", "수량", "배송상태", "주문번호", "운송장번호",
                        "메모", "상품링크", "단골템", "출처"
                    )
                )
            )
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val region = when (o.optString("region", "")) {
                    "CN" -> "중국직구"
                    "GLOBAL" -> "해외"
                    else -> "국내"
                }
                val price = o.optDouble("price", 0.0)
                val priceStr = if (price % 1.0 == 0.0) price.toLong().toString() else price.toString()
                sb.append(
                    csvRow(
                        listOf(
                            o.optLong("id", 0L).toString(),
                            o.optString("purchase_date", ""),
                            o.optString("title", ""),
                            o.optString("alias", ""),
                            o.optString("mall", ""),
                            region,
                            o.optString("category", ""),
                            priceStr,
                            o.optString("currency", "KRW"),
                            o.optInt("krw_price", 0).toString(),
                            o.optInt("quantity", 1).toString(),
                            o.optString("delivery_status", ""),
                            o.optString("order_no", ""),
                            o.optString("tracking_no", ""),
                            o.optString("memo", ""),
                            o.optString("product_url", ""),
                            if (o.optBoolean("is_favorite", false)) "Y" else "N",
                            o.optString("source_type", "")
                        )
                    )
                )
            }
            val out = contentResolver.openOutputStream(uri, "wt")
                ?: throw IllegalStateException("파일을 열 수 없습니다")
            out.use { os ->
                // UTF-8 BOM: 엑셀에서 한글 깨짐 방지
                os.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
                os.write(sb.toString().toByteArray(Charsets.UTF_8))
            }
            Toast.makeText(this@MainActivity, "📊 엑셀용 CSV 저장 완료! (${arr.length()}건)", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this@MainActivity, "CSV 저장 실패: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun csvRow(fields: List<String>): String {
        return fields.joinToString(",") { raw ->
            val needsQuote = raw.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
            if (needsQuote) "\"" + raw.replace("\"", "\"\"") + "\"" else raw
        } + "\r\n"
    }

    inner class AndroidBridge {

        @JavascriptInterface
        fun exportCsv(): String {
            return try {
                val json = db.queryPurchasesJson("", "", "", false, "date_desc", 0)
                val arr = JSONArray(json)
                if (arr.length() == 0) {
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "저장된 구매 내역이 없어 CSV로 내보낼 항목이 없어요.", Toast.LENGTH_SHORT).show()
                    }
                    return JSONObject().put("ok", false).toString()
                }
                runOnUiThread {
                    pendingCsvJson = json
                    val name = "내가뭘샀지_구매내역_${PurchaseDbHelper.todayStr()}.csv"
                    try {
                        csvSaveLauncher.launch(name)
                    } catch (e: Exception) {
                        pendingCsvJson = null
                        Toast.makeText(this@MainActivity, "저장 화면을 열 수 없어요: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
                JSONObject().put("ok", true).put("count", arr.length()).toString()
            } catch (e: Exception) {
                JSONObject().put("ok", false).put("error", e.message ?: "CSV 준비 실패").toString()
            }
        }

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
