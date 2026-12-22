package com.whatdidibuy.app

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject

/**
 * 과거 주문내역 불러오기 인앱 브라우저:
 * 사용자가 쿠팡·네이버·11번가·G마켓·알리·테무에 직접 로그인한 뒤
 * 하단 '이 화면 주문내역 가져오기' 버튼 1번으로 화면의 주문을 일괄 저장합니다.
 */
class OrderImporterActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_MALL_KEY = "mall_key"
    }

    private lateinit var webView: WebView
    private lateinit var preset: MallExtractors.MallPreset

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val mallKey = intent.getStringExtra(EXTRA_MALL_KEY) ?: "coupang"
        preset = MallExtractors.byKey(mallKey)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.WHITE)
        }

        // 상단 바
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 24, 24, 20)
            setBackgroundColor(Color.parseColor("#FFFFFF"))
        }
        val btnBack = Button(this).apply {
            text = "← 닫기"
            setBackgroundColor(Color.parseColor("#F1F5F9"))
            setTextColor(Color.parseColor("#0F172A"))
            setOnClickListener { finish() }
        }
        val titleTv = TextView(this).apply {
            text = "  📥 ${preset.name} 과거 주문 불러오기"
            textSize = 15f
            setTextColor(Color.parseColor("#0F172A"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        topBar.addView(btnBack)
        topBar.addView(titleTv)
        root.addView(topBar)

        // 안내 배너
        val tipTv = TextView(this).apply {
            text = "로그인 후 주문목록이 보이면 아래 버튼을 눌러주세요 (비번은 저장되지 않아요)"
            textSize = 12f
            setTextColor(Color.parseColor("#4F46E5"))
            setBackgroundColor(Color.parseColor("#EEF2FF"))
            setPadding(28, 16, 28, 16)
        }
        root.addView(tipTv)

        // WebView
        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        root.addView(webView)

        // 하단 원클릭 추출 버튼
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(24, 18, 24, 24)
            setBackgroundColor(Color.parseColor("#F8FAFC"))
        }
        val btnExtract = Button(this).apply {
            text = "✨ 이 화면 주문내역 가져오기"
            textSize = 15f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#4F46E5"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { runExtract() }
        }
        bottomBar.addView(btnExtract)
        root.addView(bottomBar)

        setContentView(root)
        webView.loadUrl(preset.orderListUrl)
    }

    private fun runExtract() {
        val js = MallExtractors.buildExtractorJs(preset)
        webView.evaluateJavascript(js) { rawResult ->
            if (rawResult == null || rawResult == "null") {
                Toast.makeText(this, "주문 목록이 보이는 화면에서 다시 눌러주세요.", Toast.LENGTH_SHORT).show()
                return@evaluateJavascript
            }
            try {
                // evaluateJavascript returns a JSON-quoted string
                val unquoted = JSONObject("{\"v\":$rawResult}").getString("v")
                if (unquoted.startsWith("{")) {
                    val errObj = JSONObject(unquoted)
                    Toast.makeText(this, "추출 오류: ${errObj.optString("error")}", Toast.LENGTH_SHORT).show()
                    return@evaluateJavascript
                }
                val arr = JSONArray(unquoted)
                if (arr.length() == 0) {
                    Toast.makeText(this, "화면에서 주문을 찾지 못했어요. 주문목록이 보이도록 로그인·스크롤 후 눌러주세요!", Toast.LENGTH_LONG).show()
                    return@evaluateJavascript
                }
                val db = PurchaseDbHelper(this)
                val (imp, upd, skp) = db.insertBatchDedup(arr, "webview_import")
                db.close()

                sendBroadcast(Intent(ShoppingNotificationListener.ACTION_PURCHASE_UPDATED).setPackage(packageName))
                Toast.makeText(
                    this,
                    "🎉 ${preset.name} ${imp}건 저장! (갱신 ${upd}건 · 중복 ${skp}건 제외)",
                    Toast.LENGTH_LONG
                ).show()
            } catch (e: Exception) {
                Toast.makeText(this, "파싱 실패: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }
}
