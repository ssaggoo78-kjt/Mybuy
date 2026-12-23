package com.whatdidibuy.app

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 과거 주문내역 불러오기 인앱 브라우저:
 * 사용자가 쿠팡·네이버·11번가·G마켓·알리·테무에 직접 로그인한 뒤
 * 하단 '이 화면 주문내역 가져오기' 버튼 1번으로 화면의 주문을 일괄 저장합니다.
 *
 * v1.0.2 UX 개선:
 *  - 현재 화면에서 감지된 주문 건수·날짜 범위를 실시간 상태바에 표시(2초 간격 자동 스캔, 페이지 로드/스크롤 직후 즉시 스캔)
 *  - 감지 건수에 따라 메인 버튼 라벨을 동적으로 변경
 *  - 저장 전 체크박스 미리보기 다이얼로그(전체 선택/해제, 선택한 항목만 저장)
 *  - '⬇️ 더 불러오기' 자동 스크롤(뷰포트 85%씩 0.9초 간격, 3회 연속 높이 변화 없음 또는 최대 15단계/사용자 중지 시 정지)
 *  - onPause/onDestroy에서 스캔·자동 스크롤을 안전하게 정리
 *
 * v1.0.3 웹뷰 호환 수정:
 *  - WebView 기본 UA에서 `; wv`·`Version/X.X` 토큰만 제거해 표준 모바일 Chrome UA로 요청
 *  - shouldOverrideUrlLoading: http/https는 WebView 안에서 유지, intent://는 browser_fallback_url로,
 *    aliexpress://·coupang://·market://·tel: 같은 외부 앱 스킴은 ERR_UNKNOWN_URL_SCHEME 없이 조용히 차단
 *  - 상단 바에 ↻ 새로고침 버튼 추가, 메인 프레임 onReceivedError 시 상태바에 안내 표시
 *  - useWideViewPort / loadWithOverviewMode / setSupportMultipleWindows(false) /
 *    javaScriptCanOpenWindowsAutomatically / LOAD_DEFAULT 설정
 *
 * v1.0.4:
 *  - 실시간 상태바에 저장된 주문과 대조한 `신규 N건 · 이미 저장 M건` 표시 (PurchaseDbHelper.existingFlags + OrderMatch)
 *  - 미리보기 다이얼로그: 이미 저장된 항목은 기본 미체크 + '이미 저장됨' 라벨/회색 표시, 수동 체크/해제 가능
 *  - 쿠팡: `🚀 쿠팡 전체 불러오기 (API)` 버튼으로 WebView 안에서 same-origin fetch
 *    (`/ssr/api/myorders/model`, 로그인 쿠키 재사용)로 주문목록 전체를 페이지 단위로 수집.
 *    진행률(`쿠팡 불러오는 중... N페이지 (M건)`)·중지 지원, 실패/형식 변경 시 기존 DOM 추출기로 자동 폴백.
 */
class OrderImporterActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_MALL_KEY = "mall_key"

        private const val POLL_INTERVAL_MS = 2000L
        private const val SCAN_AFTER_LOAD_MS = 600L
        private const val SCROLL_SCAN_DEBOUNCE_MS = 450L
        private const val AUTO_SCROLL_INTERVAL_MS = 900L
        private const val AUTO_SCROLL_MAX_STEPS = 15
        private const val AUTO_SCROLL_STABLE_LIMIT = 3
        private const val BLOCKED_NOTICE_THROTTLE_MS = 4000L

        private const val LABEL_EXTRACT_DEFAULT = "✨ 이 화면 주문내역 가져오기"
        private const val LABEL_AUTO_SCROLL_START = "⬇️ 더 불러오기"
        private const val LABEL_AUTO_SCROLL_STOP = "⏹ 멈추기"

        private const val API_POLL_INTERVAL_MS = 350L
        private const val LABEL_API_FETCH = "🚀 쿠팡 전체 불러오기 (API)"
        private const val LABEL_API_STOP = "⏹ 불러오기 중지"
        private const val API_FAIL_NOTICE = "API 응답 제한 — 화면 추출 모드로 전환"
    }

    private lateinit var webView: WebView
    private lateinit var preset: MallExtractors.MallPreset

    private lateinit var statusTv: TextView
    private lateinit var btnExtract: Button
    private lateinit var btnAutoScroll: Button
    private var btnApiFetch: Button? = null
    private var dbHelper: PurchaseDbHelper? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var activityResumed = false
    private var destroyed = false

    // ---- 스캔 상태 ----
    private var scanInFlight = false
    private var extractInFlight = false
    private var scrollScanScheduled = false
    private var lastScanItems: JSONArray = JSONArray()
    private var detectedCount = 0

    // ---- v1.0.4: 신규/이미 저장 대조 ----
    private var existingCount = 0

    // ---- v1.0.4: 쿠팡 API 불러오기 ----
    private var apiFetching = false
    private var apiResultActive = false
    private var apiNotice = ""
    private var apiPages = 0
    private var apiCount = 0

    // ---- 자동 스크롤 상태 ----
    private var autoScrolling = false
    private var autoStep = 0
    private var autoStableCount = 0
    private var autoLastScrollHeight = -1

    // ---- 미리보기 다이얼로그 ----
    private var previewDialog: AlertDialog? = null

    // ---- v1.0.3: 페이지 로드 오류 · 외부 앱 스킴 차단 ----
    private var lastMainFrameError: String? = null
    private var lastBlockedNoticeAt = -1L

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!activityResumed || destroyed) return
            if (!apiFetching && !apiResultActive) scanNow()
            mainHandler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    /** v1.0.4: WebView 안 쿠팡 API 수집 상태를 주기적으로 읽어 상태바에 진행률을 표시한다. */
    private val apiPollRunnable = object : Runnable {
        override fun run() {
            if (!apiFetching || destroyed) return
            if (!activityResumed) {
                mainHandler.postDelayed(this, 1000L)
                return
            }
            val self: Runnable = this
            webView.evaluateJavascript(CoupangApi.buildStateJs()) { raw ->
                if (destroyed || isFinishing || !apiFetching) return@evaluateJavascript
                val obj = parseJsObject(raw)
                if (obj == null) {
                    mainHandler.postDelayed(self, API_POLL_INTERVAL_MS)
                    return@evaluateJavascript
                }
                when (obj.optString("status", "")) {
                    "running" -> {
                        apiPages = obj.optInt("pages", apiPages)
                        apiCount = obj.optInt("count", apiCount)
                        updateStatusBar()
                        mainHandler.postDelayed(self, API_POLL_INTERVAL_MS)
                    }
                    "done" -> {
                        apiPages = obj.optInt("pages", apiPages)
                        apiCount = obj.optInt("count", apiCount)
                        val items = obj.optJSONArray("items") ?: JSONArray()
                        finishCoupangApiFetch(items, obj)
                    }
                    "error" -> finishCoupangApiFetch(JSONArray(), obj)
                    "none" -> {
                        apiFetching = false
                        handleCoupangApiFailure("상태 없음")
                    }
                    else -> mainHandler.postDelayed(self, API_POLL_INTERVAL_MS)
                }
            }
        }
    }

    private val scrollScanRunnable = Runnable {
        scrollScanScheduled = false
        if (activityResumed && !destroyed && !autoScrolling) scanNow()
    }

    private val autoScrollRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!autoScrolling || !activityResumed || destroyed) return
            val self: Runnable = this
            webView.evaluateJavascript(AUTO_SCROLL_STEP_JS) { raw ->
                if (!autoScrolling || !activityResumed || destroyed) return@evaluateJavascript
                val metrics = parseJsObject(raw)
                val scrollHeight = metrics?.optInt("h", -1) ?: -1
                if (scrollHeight > autoLastScrollHeight) {
                    autoLastScrollHeight = scrollHeight
                    autoStableCount = 0
                } else {
                    autoStableCount++
                }
                autoStep++
                // 스크롤 직후 DOM을 다시 스캔해 상태바를 갱신하고, 그 결과로 정지 여부를 판정한다
                scanNow {
                    if (!autoScrolling || !activityResumed || destroyed) return@scanNow
                    when {
                        autoStableCount >= AUTO_SCROLL_STABLE_LIMIT -> {
                            stopAutoScroll(
                                notify = true,
                                reason = "끝까지 내려갔어요"
                            )
                        }
                        autoStep >= AUTO_SCROLL_MAX_STEPS -> {
                            stopAutoScroll(
                                notify = true,
                                reason = "최대 ${AUTO_SCROLL_MAX_STEPS}단계까지 내려갔어요"
                            )
                        }
                        else -> {
                            mainHandler.postDelayed(self, AUTO_SCROLL_INTERVAL_MS)
                        }
                    }
                }
            }
        }
    }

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
            setPadding(dp(12), dp(10), dp(12), dp(8))
            setBackgroundColor(Color.parseColor("#FFFFFF"))
        }
        val btnBack = Button(this).apply {
            text = "← 닫기"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setBackgroundColor(Color.parseColor("#F1F5F9"))
            setTextColor(Color.parseColor("#0F172A"))
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { finish() }
        }
        val titleTv = TextView(this).apply {
            text = "  📥 ${preset.name} 과거 주문 불러오기"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(Color.parseColor("#0F172A"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnRefresh = Button(this).apply {
            text = "↻"
            contentDescription = "새로고침"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(Color.parseColor("#0F172A"))
            setBackgroundColor(Color.parseColor("#F1F5F9"))
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(10), 0, dp(10), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(36)
            ).apply { marginStart = dp(6) }
            setOnClickListener { reloadCurrentPage() }
        }
        topBar.addView(btnBack)
        topBar.addView(titleTv)
        topBar.addView(btnRefresh)
        root.addView(topBar)

        // 안내 배너
        val tipTv = TextView(this).apply {
            text = "로그인 후 주문목록이 보이면 아래 버튼을 눌러주세요 (비번은 저장되지 않아요)"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor("#4F46E5"))
            setBackgroundColor(Color.parseColor("#EEF2FF"))
            setPadding(dp(14), dp(8), dp(14), dp(8))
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
            // v1.0.3: 표준 모바일 Chrome처럼 보이도록 WebView 표시(; wv, Version/X.X)를 뺀 UA 사용
            cleanUserAgent(settings.userAgentString)?.let { settings.userAgentString = it }
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.setSupportMultipleWindows(false)
            settings.javaScriptCanOpenWindowsAutomatically = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    if (destroyed) return
                    stopAutoScroll(notify = false)
                    lastScanItems = JSONArray()
                    detectedCount = 0
                    existingCount = 0
                    lastMainFrameError = null
                    // v1.0.4: 페이지 이동 시 API 결과/알림 상태 초기화
                    if (apiFetching) {
                        apiFetching = false
                        mainHandler.removeCallbacks(apiPollRunnable)
                        btnApiFetch?.text = LABEL_API_FETCH
                    }
                    apiResultActive = false
                    apiNotice = ""
                    apiPages = 0
                    apiCount = 0
                    statusTv.text = "현재 화면 확인 중..."
                    if (!extractInFlight) btnExtract.text = LABEL_EXTRACT_DEFAULT
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (!activityResumed || destroyed) return
                    schedulePoll(SCAN_AFTER_LOAD_MS)
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val url = request?.url?.toString() ?: return false
                    return handleUrlLoading(view, url)
                }

                @Deprecated("Deprecated in Java")
                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                    val u = url ?: return false
                    return handleUrlLoading(view, u)
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (destroyed || request?.isForMainFrame != true) return
                    val desc = error?.description?.toString()?.trim().orEmpty()
                    lastMainFrameError = buildString {
                        append("⚠️ 페이지를 불러오지 못했어요")
                        if (desc.isNotBlank()) append(" (").append(desc).append(")")
                        append(" · ↻ 새로고침을 눌러 다시 시도해 주세요")
                    }
                    if (::statusTv.isInitialized) updateStatusBar()
                }
            }
            webChromeClient = WebChromeClient()
            setOnScrollChangeListener { _, _, _, _, _ ->
                if (!activityResumed || destroyed || autoScrolling) return@setOnScrollChangeListener
                if (!scrollScanScheduled) {
                    scrollScanScheduled = true
                    mainHandler.postDelayed(scrollScanRunnable, SCROLL_SCAN_DEBOUNCE_MS)
                }
            }
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        root.addView(webView)

        // 실시간 감지 상태바 (하단 버튼 위)
        statusTv = TextView(this).apply {
            text = "현재 화면 감지: 0건 (주문목록 화면으로 이동·로그인해 주세요)"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(Color.parseColor("#334155"))
            setBackgroundColor(Color.parseColor("#F1F5F9"))
            setPadding(dp(14), dp(8), dp(14), dp(8))
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        }
        root.addView(statusTv)

        // v1.0.4: 쿠팡 API 전체 불러오기 버튼 (쿠팡일 때만 표시)
        if (preset.key == "coupang") {
            val apiRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(10), dp(6), dp(10), 0)
                setBackgroundColor(Color.parseColor("#F8FAFC"))
            }
            val apiBtn = Button(this).apply {
                text = LABEL_API_FETCH
                isAllCaps = false
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#0E7490"))
                setPadding(dp(8), 0, dp(8), 0)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(42)
                )
                setOnClickListener { onCoupangApiClicked() }
            }
            btnApiFetch = apiBtn
            apiRow.addView(apiBtn)
            root.addView(apiRow)
        }

        // 하단 버튼 바: [미리보기·저장] + [더 불러오기]
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(10))
            setBackgroundColor(Color.parseColor("#F8FAFC"))
        }
        btnExtract = Button(this).apply {
            text = LABEL_EXTRACT_DEFAULT
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#4F46E5"))
            setPadding(dp(6), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
            setOnClickListener { onExtractClicked() }
        }
        btnAutoScroll = Button(this).apply {
            text = LABEL_AUTO_SCROLL_START
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(Color.parseColor("#1E293B"))
            setBackgroundColor(Color.parseColor("#E2E8F0"))
            setPadding(dp(8), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(48)
            ).apply { marginStart = dp(8) }
            setOnClickListener { toggleAutoScroll() }
        }
        bottomBar.addView(btnExtract)
        bottomBar.addView(btnAutoScroll)
        root.addView(bottomBar)

        setContentView(root)
        webView.loadUrl(preset.orderListUrl)
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        scanInFlight = false
        schedulePoll(300L)
        if (apiFetching) {
            mainHandler.removeCallbacks(apiPollRunnable)
            mainHandler.postDelayed(apiPollRunnable, 300L)
        }
    }

    override fun onPause() {
        super.onPause()
        activityResumed = false
        stopPolling()
        stopAutoScroll(notify = false)
    }

    override fun onDestroy() {
        destroyed = true
        activityResumed = false
        stopPolling()
        mainHandler.removeCallbacks(apiPollRunnable)
        stopAutoScroll(notify = false)
        mainHandler.removeCallbacksAndMessages(null)
        previewDialog?.let { d ->
            if (d.isShowing) d.dismiss()
        }
        previewDialog = null
        dbHelper?.close()
        dbHelper = null
        super.onDestroy()
    }

    private fun db(): PurchaseDbHelper {
        val existing = dbHelper
        if (existing != null) return existing
        val created = PurchaseDbHelper(this)
        dbHelper = created
        return created
    }

    // ---------------------------------------------------------------------
    // 스캔 / 상태 표시
    // ---------------------------------------------------------------------

    private fun schedulePoll(delay: Long) {
        mainHandler.removeCallbacks(pollRunnable)
        if (activityResumed && !destroyed) mainHandler.postDelayed(pollRunnable, delay)
    }

    private fun stopPolling() {
        mainHandler.removeCallbacks(pollRunnable)
        mainHandler.removeCallbacks(scrollScanRunnable)
        scrollScanScheduled = false
    }

    private fun scanNow(onDone: (() -> Unit)? = null) {
        if (destroyed || !activityResumed) {
            onDone?.invoke()
            return
        }
        if (scanInFlight) {
            onDone?.invoke()
            return
        }
        scanInFlight = true
        requestExtract { items, error ->
            scanInFlight = false
            if (destroyed || isFinishing || isDestroyed) return@requestExtract
            if (error == null && items != null && !apiFetching && !apiResultActive) applyScanResult(items)
            onDone?.invoke()
        }
    }

    private fun requestExtract(onResult: (JSONArray?, String?) -> Unit) {
        if (destroyed) return
        val js = MallExtractors.buildExtractorJs(preset)
        try {
            webView.evaluateJavascript(js) { raw ->
                if (destroyed || isFinishing) return@evaluateJavascript
                try {
                    if (raw == null || raw == "null") {
                        onResult(null, null)
                        return@evaluateJavascript
                    }
                    // evaluateJavascript returns a JSON-quoted string
                    val unquoted = JSONObject("{\"v\":$raw}").getString("v")
                    val t = unquoted.trim()
                    if (t.startsWith("{")) {
                        val errObj = JSONObject(t)
                        onResult(null, errObj.optString("error").ifBlank { "알 수 없는 오류" })
                        return@evaluateJavascript
                    }
                    onResult(JSONArray(t), null)
                } catch (e: Exception) {
                    onResult(null, e.message ?: "파싱 실패")
                }
            }
        } catch (e: Exception) {
            onResult(null, e.message ?: "실행 실패")
        }
    }

    private fun parseJsObject(raw: String?): JSONObject? {
        if (raw == null || raw == "null") return null
        return try {
            val unquoted = JSONObject("{\"v\":$raw}").getString("v").trim()
            if (unquoted.startsWith("{")) JSONObject(unquoted) else null
        } catch (e: Exception) {
            null
        }
    }

    private fun applyScanResult(items: JSONArray) {
        lastScanItems = items
        detectedCount = items.length()
        // v1.0.4: 저장된 주문과 대조해 신규/이미 저장 건수 계산
        val flags = try {
            db().existingFlags(items)
        } catch (e: Exception) {
            BooleanArray(detectedCount)
        }
        existingCount = flags.count { it }
        val range = dateRange(items)
        updateStatusBar(range)
        if (!extractInFlight) {
            val newCount = (detectedCount - existingCount).coerceAtLeast(0)
            btnExtract.text = when {
                detectedCount <= 0 -> LABEL_EXTRACT_DEFAULT
                newCount > 0 -> "✨ 신규 ${newCount}건 미리보기 · 저장"
                else -> "✨ 저장된 ${detectedCount}건 미리보기"
            }
        }
    }

    private fun updateStatusBar(range: String = dateRange(lastScanItems)) {
        val loadError = lastMainFrameError
        val newCount = (detectedCount - existingCount).coerceAtLeast(0)
        val r = if (range.isNotBlank()) " · $range" else ""
        val text = when {
            apiFetching -> "쿠팡 불러오는 중... ${apiPages}페이지 (${apiCount}건)"
            apiResultActive && detectedCount > 0 -> {
                val base = "쿠팡 불러오기 완료: ${detectedCount}건 (신규 ${newCount}건 · 이미 저장 ${existingCount}건)$r"
                if (apiNotice.isNotBlank()) "$base · $apiNotice" else base
            }
            autoScrolling -> {
                if (detectedCount > 0) {
                    "불러오는 중... 감지 ${detectedCount}건 (신규 ${newCount}건 · 이미 저장 ${existingCount}건)$r"
                } else {
                    "불러오는 중... 감지: 0건"
                }
            }
            detectedCount > 0 -> {
                val prefix = if (apiNotice.isNotBlank()) "$apiNotice · " else ""
                "${prefix}감지 ${detectedCount}건 (신규 ${newCount}건 · 이미 저장 ${existingCount}건)$r"
            }
            !loadError.isNullOrBlank() -> loadError
            apiNotice.isNotBlank() -> apiNotice
            else -> "현재 화면 감지: 0건 (주문목록 화면으로 이동·로그인해 주세요)"
        }
        statusTv.text = text
        when {
            apiFetching || autoScrolling || (apiResultActive && detectedCount > 0) -> {
                statusTv.setBackgroundColor(Color.parseColor("#EEF2FF"))
                statusTv.setTextColor(Color.parseColor("#4338CA"))
            }
            detectedCount == 0 && !loadError.isNullOrBlank() -> {
                statusTv.setBackgroundColor(Color.parseColor("#FEF2F2"))
                statusTv.setTextColor(Color.parseColor("#B91C1C"))
            }
            apiNotice.isNotBlank() && !apiResultActive -> {
                statusTv.setBackgroundColor(Color.parseColor("#FEF3C7"))
                statusTv.setTextColor(Color.parseColor("#92400E"))
            }
            else -> {
                statusTv.setBackgroundColor(Color.parseColor("#F1F5F9"))
                statusTv.setTextColor(Color.parseColor("#334155"))
            }
        }
    }

    private fun dateRange(items: JSONArray): String {
        var minDate: String? = null
        var maxDate: String? = null
        for (i in 0 until items.length()) {
            val d = items.optJSONObject(i)?.optString("purchase_date", "")?.trim() ?: continue
            if (d.length != 10 || d[4] != '-' || d[7] != '-') continue
            if (minDate == null || d < minDate) minDate = d
            if (maxDate == null || d > maxDate) maxDate = d
        }
        val lo = minDate ?: return ""
        val hi = maxDate ?: return ""
        return if (lo == hi) lo else "$lo ~ $hi"
    }

    // ---------------------------------------------------------------------
    // 미리보기 + 선택 저장
    // ---------------------------------------------------------------------

    private fun onExtractClicked() {
        if (destroyed) return
        if (autoScrolling) stopAutoScroll(notify = false)
        if (extractInFlight) return
        if (apiFetching) {
            Toast.makeText(this, "쿠팡 불러오는 중이에요. 잠시만 기다려 주세요", Toast.LENGTH_SHORT).show()
            return
        }
        // v1.0.4: API로 불러온 결과가 있으면 그 목록 그대로 미리보기
        if (apiResultActive && lastScanItems.length() > 0) {
            applyScanResult(lastScanItems)
            showPreviewDialog(lastScanItems)
            return
        }
        extractInFlight = true
        btnExtract.isEnabled = false
        btnExtract.text = "화면 확인 중..."
        requestExtract { items, error ->
            extractInFlight = false
            btnExtract.isEnabled = true
            if (destroyed || isFinishing || isDestroyed) return@requestExtract
            if (error != null) {
                applyScanResult(lastScanItems)
                Toast.makeText(this, "추출 오류: $error", Toast.LENGTH_SHORT).show()
                return@requestExtract
            }
            val arr = items ?: JSONArray()
            applyScanResult(arr)
            if (arr.length() == 0) {
                Toast.makeText(
                    this,
                    "화면에서 주문을 찾지 못했어요. 주문목록이 보이도록 로그인·스크롤 후 다시 눌러주세요!",
                    Toast.LENGTH_LONG
                ).show()
                return@requestExtract
            }
            showPreviewDialog(arr)
        }
    }

    private fun showPreviewDialog(items: JSONArray) {
        val n = items.length()
        if (n == 0) return
        // v1.0.4: 이미 저장된 항목은 판정해서 기본 미체크 + '이미 저장됨' 표시
        val existingFlags = try {
            db().existingFlags(items)
        } catch (e: Exception) {
            BooleanArray(n)
        }
        val existingN = existingFlags.count { it }
        val newN = n - existingN
        val checked = BooleanArray(n) { !existingFlags[it] }
        val rangeText = dateRange(items)

        // 헤더: 날짜 범위 · 전체/신규/이미 저장 건수 + 전체 선택/해제
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(10), dp(10), dp(4))
        }
        val headerTv = TextView(this).apply {
            text = buildString {
                if (rangeText.isNotBlank()) append(rangeText).append(" · ")
                append("전체 ${n}건 · 신규 ${newN}건 · 이미 저장 ${existingN}건")
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(Color.parseColor("#64748B"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val toggleTv = TextView(this).apply {
            text = "전체 해제"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(Color.parseColor("#4F46E5"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            isClickable = true
            isFocusable = true
        }
        header.addView(headerTv)
        header.addView(toggleTv)

        // 리스트 높이: 화면 높이의 약 45% (100건 이상이어도 ListView 재사용으로 부드럽게 스크롤)
        val screenH = resources.displayMetrics.heightPixels
        val listHeight = (screenH * 0.45f).toInt().coerceIn(dp(200), dp(480))

        var positiveBtn: Button? = null
        var adapter: PreviewAdapter? = null

        fun updateButtons() {
            val cnt = checked.count { it }
            positiveBtn?.text = "선택 저장 (${cnt}건)"
            positiveBtn?.isEnabled = cnt > 0
            toggleTv.text = if (cnt == n && n > 0) "전체 해제" else "전체 선택"
        }

        val listView = ListView(this).apply {
            adapter = PreviewAdapter(items, checked, existingFlags) { updateButtons() }
            divider = ColorDrawable(Color.parseColor("#E2E8F0"))
            dividerHeight = dp(1)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                listHeight
            )
        }
        adapter = listView.adapter as PreviewAdapter

        toggleTv.setOnClickListener {
            val target = !checked.all { it }
            for (i in checked.indices) checked[i] = target
            adapter?.notifyDataSetChanged()
            updateButtons()
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(header)
            addView(listView)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("${preset.name} ${n}건 확인 (신규 ${newN}건)")
            .setView(container)
            .setPositiveButton("선택 저장 (${newN}건)", null)
            .setNegativeButton("취소", null)
            .create()

        dialog.setOnShowListener {
            positiveBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            positiveBtn?.setOnClickListener {
                val selected = JSONArray()
                for (i in 0 until n) {
                    if (checked[i]) items.optJSONObject(i)?.let { selected.put(it) }
                }
                if (selected.length() == 0) return@setOnClickListener
                try {
                    val db = db()
                    val (imp, upd, skp) = db.insertBatchDedup(selected, "webview_import")
                    sendBroadcast(
                        Intent(ShoppingNotificationListener.ACTION_PURCHASE_UPDATED)
                            .setPackage(packageName)
                    )
                    Toast.makeText(
                        this,
                        "🎉 선택한 ${selected.length()}건 중 ${imp}건 저장! (갱신 ${upd}건 · 중복 ${skp}건 제외)",
                        Toast.LENGTH_LONG
                    ).show()
                    dialog.dismiss()
                    // 저장 후 신규/이미 저장 건수·버튼 라벨 갱신
                    if (lastScanItems.length() > 0) applyScanResult(lastScanItems)
                } catch (e: Exception) {
                    Toast.makeText(this, "저장 실패: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
            updateButtons()
        }
        dialog.setOnDismissListener { previewDialog = null }
        previewDialog = dialog
        dialog.show()
    }

    private class RowHolder(
        val checkBox: CheckBox,
        val title: TextView,
        val meta: TextView
    )

    private inner class PreviewAdapter(
        private val items: JSONArray,
        private val checked: BooleanArray,
        private val existingFlags: BooleanArray,
        private val onChanged: () -> Unit
    ) : BaseAdapter() {

        override fun getCount(): Int = items.length()

        override fun getItem(position: Int): Any? = items.optJSONObject(position)

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row: LinearLayout
            val holder: RowHolder
            if (convertView == null) {
                row = LinearLayout(this@OrderImporterActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10), dp(7), dp(16), dp(7))
                    isClickable = true
                }
                val cb = CheckBox(this@OrderImporterActivity).apply {
                    isClickable = false
                    isFocusable = false
                }
                val texts = LinearLayout(this@OrderImporterActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f
                    )
                }
                val titleTv = TextView(this@OrderImporterActivity).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
                val metaTv = TextView(this@OrderImporterActivity).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(Color.parseColor("#64748B"))
                    setPadding(0, dp(2), 0, 0)
                }
                texts.addView(titleTv)
                texts.addView(metaTv)
                row.addView(cb)
                row.addView(texts)
                holder = RowHolder(cb, titleTv, metaTv)
                row.tag = holder
            } else {
                row = convertView as LinearLayout
                holder = row.tag as RowHolder
            }

            val obj = items.optJSONObject(position) ?: JSONObject()
            val date = obj.optString("purchase_date", "").trim()
            val rawTitle = obj.optString("title", "").trim().ifBlank { "(제목 없음)" }
            val isExisting = position < existingFlags.size && existingFlags[position]
            holder.title.text = if (date.isNotBlank()) "[$date] $rawTitle" else rawTitle
            holder.title.setTextColor(Color.parseColor(if (isExisting) "#94A3B8" else "#0F172A"))
            val meta = buildMetaText(obj)
            holder.meta.text = if (isExisting) "이미 저장됨 · $meta" else meta
            holder.meta.setTextColor(Color.parseColor(if (isExisting) "#94A3B8" else "#64748B"))
            holder.checkBox.isChecked = checked[position]
            row.setOnClickListener {
                checked[position] = !checked[position]
                notifyDataSetChanged()
                onChanged()
            }
            return row
        }
    }

    private fun buildMetaText(obj: JSONObject): String {
        val price = obj.optDouble("price", 0.0)
        val currency = obj.optString("currency", preset.defaultCurrency).uppercase(Locale.ROOT)
        val status = obj.optString("delivery_status", "").trim()
        val priceStr = formatPrice(price, currency)
        return if (status.isNotBlank()) "$priceStr · $status" else priceStr
    }

    private fun formatPrice(price: Double, currency: String): String {
        if (price.isNaN() || price <= 0.0) return "가격 미상"
        return when (currency) {
            "USD" -> "US$" + String.format(Locale.US, "%,.2f", price)
            "CNY" -> "CN¥" + String.format(Locale.US, "%,.2f", price)
            "JPY" -> "¥" + String.format(Locale.US, "%,.0f", price)
            "EUR" -> "€" + String.format(Locale.US, "%,.2f", price)
            else -> String.format(Locale.KOREA, "%,.0f", price) + "원"
        }
    }

    // ---------------------------------------------------------------------
    // 자동 스크롤
    // ---------------------------------------------------------------------

    private fun toggleAutoScroll() {
        if (autoScrolling) stopAutoScroll(notify = false) else startAutoScroll()
    }

    private fun startAutoScroll() {
        if (autoScrolling || destroyed || apiFetching) return
        // v1.0.4: API 결과 화면에서 '더 불러오기'를 누르면 DOM 추출 모드로 돌아간다
        if (apiResultActive) {
            apiResultActive = false
            apiNotice = ""
            lastScanItems = JSONArray()
            detectedCount = 0
            existingCount = 0
        }
        autoScrolling = true
        autoStep = 0
        autoStableCount = 0
        autoLastScrollHeight = -1
        btnAutoScroll.text = LABEL_AUTO_SCROLL_STOP
        updateStatusBar()
        mainHandler.removeCallbacks(autoScrollRunnable)
        mainHandler.postDelayed(autoScrollRunnable, 100L)
    }

    private fun stopAutoScroll(notify: Boolean, reason: String? = null) {
        val wasScrolling = autoScrolling
        autoScrolling = false
        mainHandler.removeCallbacks(autoScrollRunnable)
        if (::btnAutoScroll.isInitialized) btnAutoScroll.text = LABEL_AUTO_SCROLL_START
        if (wasScrolling && ::statusTv.isInitialized) updateStatusBar()
        if (notify && reason != null && !destroyed && !isFinishing) {
            Toast.makeText(
                this,
                "${reason} (${detectedCount}건 감지)",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    // ---------------------------------------------------------------------
    // v1.0.4: 쿠팡 주문목록 JSON API 전체 불러오기 (실패 시 DOM 폴백)
    // ---------------------------------------------------------------------

    private fun onCoupangApiClicked() {
        if (destroyed || preset.key != "coupang") return
        val btn = btnApiFetch ?: return
        if (apiFetching) {
            // 이미 불러오는 중 → 중지 요청 (현재 페이지까지 모은 부분 결과로 마무리)
            btn.text = "중지 중..."
            webView.evaluateJavascript(CoupangApi.buildCancelJs()) { _ -> }
            return
        }
        val host = try {
            Uri.parse(webView.url.orEmpty()).host.orEmpty()
        } catch (e: Exception) {
            ""
        }
        if (!host.equals("mc.coupang.com", ignoreCase = true)) {
            Toast.makeText(this, "쿠팡 주문목록 페이지(mc.coupang.com)에서 눌러주세요", Toast.LENGTH_LONG).show()
            return
        }
        if (autoScrolling) stopAutoScroll(notify = false)
        apiFetching = true
        apiResultActive = false
        apiNotice = ""
        apiPages = 0
        apiCount = 0
        btn.text = LABEL_API_STOP
        updateStatusBar()
        webView.evaluateJavascript(CoupangApi.buildStartJs()) { raw ->
            if (destroyed || isFinishing || !apiFetching) return@evaluateJavascript
            val obj = parseJsObject(raw)
            if (obj == null || !obj.optBoolean("started", false)) {
                apiFetching = false
                btn.text = LABEL_API_FETCH
                val msg = obj?.optString("error", "").orEmpty()
                Toast.makeText(
                    this,
                    "API 불러오기를 시작하지 못했어요" + (if (msg.isNotBlank()) " ($msg)" else ""),
                    Toast.LENGTH_SHORT
                ).show()
                handleCoupangApiFailure()
                return@evaluateJavascript
            }
            mainHandler.removeCallbacks(apiPollRunnable)
            mainHandler.postDelayed(apiPollRunnable, API_POLL_INTERVAL_MS)
        }
    }

    private fun finishCoupangApiFetch(items: JSONArray, obj: JSONObject) {
        if (!apiFetching) return
        apiFetching = false
        mainHandler.removeCallbacks(apiPollRunnable)
        btnApiFetch?.text = LABEL_API_FETCH
        if (items.length() == 0) {
            handleCoupangApiFailure(obj.optString("error", "").ifBlank { obj.optString("note", "") })
            return
        }
        apiResultActive = true
        val stopped = obj.optBoolean("stopped", false)
        val note = obj.optString("note", "").trim()
        val error = obj.optString("error", "").trim()
        apiNotice = when {
            stopped -> "사용자 중지"
            note.isNotBlank() -> note
            error.isNotBlank() -> "일부 오류(${CoupangApi.friendlyError(error)})"
            else -> ""
        }
        applyScanResult(items)
        Toast.makeText(this, "쿠팡 ${apiPages}페이지 · ${items.length()}건 불러왔어요", Toast.LENGTH_SHORT).show()
        if (!isFinishing && !isDestroyed && activityResumed) showPreviewDialog(items)
    }

    private fun handleCoupangApiFailure(reason: String = "") {
        apiFetching = false
        apiResultActive = false
        mainHandler.removeCallbacks(apiPollRunnable)
        btnApiFetch?.text = LABEL_API_FETCH
        apiNotice = API_FAIL_NOTICE
        updateStatusBar()
        Toast.makeText(
            this,
            if (reason.isBlank()) API_FAIL_NOTICE else "$API_FAIL_NOTICE (${CoupangApi.friendlyError(reason)})",
            Toast.LENGTH_LONG
        ).show()
        // 기존 DOM 추출기로 폴백: 현재 화면을 다시 스캔하고, 항목이 있으면 미리보기까지 연다
        mainHandler.postDelayed({
            if (destroyed || !activityResumed || apiFetching || apiResultActive) return@postDelayed
            scanNow {
                if (!destroyed && activityResumed && detectedCount > 0 && !isFinishing && !isDestroyed) {
                    onExtractClicked()
                }
            }
        }, 400L)
    }

    // ---------------------------------------------------------------------
    // v1.0.3: 새로고침 · 외부 앱 스킴 차단 · UA 정리
    // ---------------------------------------------------------------------

    private fun reloadCurrentPage() {
        if (destroyed || !::webView.isInitialized) return
        lastMainFrameError = null
        if (apiFetching) {
            apiFetching = false
            mainHandler.removeCallbacks(apiPollRunnable)
            btnApiFetch?.text = LABEL_API_FETCH
        }
        apiResultActive = false
        apiNotice = ""
        if (::statusTv.isInitialized) statusTv.text = "새로고침 중..."
        val current = webView.url
        if (!current.isNullOrBlank() && current.startsWith("http", ignoreCase = true)) {
            webView.reload()
        } else {
            webView.loadUrl(preset.orderListUrl)
        }
    }

    /**
     * true = WebView가 직접 처리(=이동 안 함 / 외부 처리), false = WebView 안에서 그대로 연다.
     */
    private fun handleUrlLoading(view: WebView?, url: String): Boolean {
        val u = url.trim()
        val lower = u.lowercase(Locale.ROOT)
        if (lower.startsWith("http://") || lower.startsWith("https://") ||
            lower.startsWith("about:") || lower.startsWith("blob:") ||
            lower.startsWith("data:") || lower.startsWith("javascript:")
        ) {
            return false
        }
        if (lower.startsWith("intent:")) {
            return handleIntentUrl(view, u)
        }
        // aliexpress://, tmall://, coupang://, market://, tel: 등 외부 앱 딥링크는 조용히 막는다
        notifyBlockedExternal()
        return true
    }

    private fun handleIntentUrl(view: WebView?, url: String): Boolean {
        try {
            val intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
            val fallback = intent.getStringExtra("browser_fallback_url")?.trim().orEmpty()
            if (fallback.startsWith("http://", ignoreCase = true) ||
                fallback.startsWith("https://", ignoreCase = true)
            ) {
                view?.loadUrl(fallback)
                return true
            }
        } catch (e: Exception) {
            // 해석에 실패해도 WebView 오류 화면 대신 조용히 넘어간다
        }
        notifyBlockedExternal()
        return true
    }

    private fun notifyBlockedExternal() {
        if (destroyed || isFinishing) return
        val now = SystemClock.elapsedRealtime()
        if (lastBlockedNoticeAt >= 0 && now - lastBlockedNoticeAt < BLOCKED_NOTICE_THROTTLE_MS) return
        lastBlockedNoticeAt = now
        Toast.makeText(this, "외부 앱 이동을 막고 웹으로 계속 엽니다", Toast.LENGTH_SHORT).show()
    }

    /**
     * WebView 기본 UA에서 모바일 WebView 표시(`; wv`)와 `Version/X.X` 토큰만 제거해
     * 표준 모바일 Chrome UA처럼 만든다. (Chrome 버전은 기기 UA 값을 그대로 사용)
     * 정리 결과가 UA처럼 보이지 않으면 null을 돌려 원본을 유지하게 한다.
     */
    private fun cleanUserAgent(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        var ua = raw
        ua = ua.replace(Regex(";\\s*wv(?=\\s*[;)])"), "")
        ua = ua.replace(Regex("(?<=\\()\\s*wv\\s*;\\s*"), "")
        ua = ua.replace(Regex("\\bVersion/[0-9.]+\\s*"), "")
        ua = ua.replace(Regex("\\s{2,}"), " ").trim()
        if (!ua.contains("Mozilla", ignoreCase = true) || !ua.contains("Chrome/", ignoreCase = true)) return null
        return ua
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }
}

/**
 * 안전한 자동 스크롤 한 단계 JS: 클릭 없이 window(또는 고정 내부 스크롤 컨테이너)만
 * 뷰포트 높이의 85%만큼 아래로 내리고, 스크롤 높이·위치를 JSON으로 돌려준다.
 */
private val AUTO_SCROLL_STEP_JS = """
(function() {
  try {
    var doc = document.scrollingElement || document.documentElement || document.body;
    var vh = window.innerHeight || (doc ? doc.clientHeight : 0) || 800;
    var step = Math.max(240, Math.round(vh * 0.85));
    var before = doc ? (doc.scrollTop || 0) : 0;
    window.scrollBy(0, step);
    var after = doc ? (doc.scrollTop || 0) : 0;
    var h = doc ? (doc.scrollHeight || 0) : 0;
    var y = after;
    if (after <= before + 1) {
      // window가 안 움직이면(고정 내부 스크롤 컨테이너) 가장 큰 스크롤 영역을 내린다
      var best = null, bestDelta = 0;
      var els = document.querySelectorAll('div,main,section,ul,ol');
      var lim = Math.min(els.length, 300);
      for (var i = 0; i < lim; i++) {
        var el = els[i];
        var ch = el.clientHeight || 0;
        var delta = (el.scrollHeight || 0) - ch;
        if (ch >= vh * 0.4 && delta > bestDelta) { bestDelta = delta; best = el; }
      }
      if (best) {
        var b0 = best.scrollTop || 0;
        var s2 = Math.max(200, Math.round((best.clientHeight || vh) * 0.85));
        best.scrollTop = Math.min(b0 + s2, best.scrollHeight || (b0 + s2));
        var b1 = best.scrollTop || 0;
        if (b1 > b0) {
          h = Math.max(h, best.scrollHeight || 0);
          y = Math.max(y, b1);
        }
      }
    }
    var atBottom = (y + vh) >= (h - 8);
    return JSON.stringify({ h: h, y: y, atBottom: atBottom });
  } catch (e) {
    return JSON.stringify({ error: String(e) });
  }
})();
""".trimIndent()
