package com.whatdidibuy.app

import android.app.Notification
import android.content.Intent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 쿠팡·네이버·11번가·G마켓·알리·테무·무신사·카드사·택배 푸시 알림을
 * 백그라운드에서 자동 감지해 '내가 뭘 샀지?' 로컬 DB에 저장하는 리스너.
 */
class ShoppingNotificationListener : NotificationListenerService() {

    companion object {
        const val ACTION_PURCHASE_UPDATED = "com.whatdidibuy.app.PURCHASE_UPDATED"

        // 패키지명 → (쇼핑몰명, 지역, 기본통화)
        private val PACKAGE_MALL_MAP = mapOf(
            "com.coupang.mobile" to Triple("쿠팡", "KR", "KRW"),
            "com.nhn.android.search" to Triple("네이버쇼핑", "KR", "KRW"),
            "com.naverfin.payapp" to Triple("네이버쇼핑", "KR", "KRW"),
            "com.elevenst" to Triple("11번가", "KR", "KRW"),
            "com.ebay.kr.gmarket" to Triple("G마켓", "KR", "KRW"),
            "com.ebay.kr.auction" to Triple("옥션", "KR", "KRW"),
            "com.musinsa.store" to Triple("무신사", "KR", "KRW"),
            "com.oliveyoung" to Triple("올리브영", "KR", "KRW"),
            "kr.co.ssg" to Triple("SSG", "KR", "KRW"),
            "com.dbs.kurly.m2" to Triple("컬리", "KR", "KRW"),
            "net.bucketplace" to Triple("오늘의집", "KR", "KRW"),
            "com.towneers.www" to Triple("당근", "KR", "KRW"),
            "com.alibaba.aliexpresshd" to Triple("알리익스프레스", "CN", "USD"),
            "com.einnovation.temu" to Triple("테무", "CN", "KRW"),
            "com.taobao.taobao" to Triple("타오바오", "CN", "CNY"),
            "com.zzkko" to Triple("쉬인", "CN", "KRW"),
            "com.amazon.mShop.android.shopping" to Triple("아마존", "GLOBAL", "USD"),
            // 알림톡/간편결제/카드 앱은 텍스트 안에서 쇼핑몰명 추정
            "com.kakao.talk" to Triple("", "KR", "KRW"),
            "viva.republica.toss" to Triple("", "KR", "KRW"),
            "com.kakaopay.app" to Triple("", "KR", "KRW"),
            "kr.co.samsungcard.mpocket" to Triple("", "KR", "KRW"),
            "com.shcard.smartpay" to Triple("", "KR", "KRW"),
            "com.hyundaicard.appcard" to Triple("", "KR", "KRW"),
            "com.kbcard.cxh.appcard" to Triple("", "KR", "KRW")
        )

        private val POSITIVE_KWS = listOf(
            "주문완료", "주문 완료", "결제완료", "결제 완료", "결제가 완료", "구매완료", "구매 완료",
            "배송시작", "배송 시작", "배송출발", "출고", "발송", "통관", "배송완료", "배송 완료", "도착했습니다", "문앞",
            "승인", "order confirmed", "shipped", "delivered", "out for delivery"
        )

        private val NEGATIVE_KWS = listOf(
            "광고", "(광고)", "[광고]", "쿠폰", "특가", "세일", "할인", "이벤트", "장바구니",
            "리뷰", "후기", "포인트", "출석", "추천", "인증번호", "로그인", "초대", "라이브",
            "flash sale", "off your", "promo", "wishlist"
        )

        private val MALL_TEXT_HINTS = listOf(
            "쿠팡" to Pair("쿠팡", "KR"),
            "네이버" to Pair("네이버쇼핑", "KR"),
            "11번가" to Pair("11번가", "KR"),
            "지마켓" to Pair("G마켓", "KR"),
            "g마켓" to Pair("G마켓", "KR"),
            "옥션" to Pair("옥션", "KR"),
            "무신사" to Pair("무신사", "KR"),
            "올리브영" to Pair("올리브영", "KR"),
            "오늘의집" to Pair("오늘의집", "KR"),
            "컬리" to Pair("컬리", "KR"),
            "알리익스프레스" to Pair("알리익스프레스", "CN"),
            "aliexpress" to Pair("알리익스프레스", "CN"),
            "테무" to Pair("테무", "CN"),
            "temu" to Pair("테무", "CN"),
            "타오바오" to Pair("타오바오", "CN"),
            "쉬인" to Pair("쉬인", "CN"),
            "아마존" to Pair("아마존", "GLOBAL")
        )
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        val pkg = sbn.packageName ?: return
        val mapped = PACKAGE_MALL_MAP[pkg] ?: return

        val prefs = getSharedPreferences("buybox_prefs", MODE_PRIVATE)
        if (!prefs.getBoolean("auto_notif_enabled", true)) return

        val extras = sbn.notification?.extras ?: return
        val nTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val nBig = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val nText = if (nBig.length > 5) nBig else extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val full = "$nTitle $nText".trim()
        if (full.length < 6) return

        val low = full.lowercase(Locale.ROOT)
        if (NEGATIVE_KWS.any { low.contains(it) }) return
        if (!POSITIVE_KWS.any { low.contains(it) }) return

        var (mall, region, currency) = mapped
        if (mall.isBlank()) {
            val found = MALL_TEXT_HINTS.firstOrNull { low.contains(it.first) }
            if (found != null) {
                mall = found.second.first
                region = found.second.second
            } else {
                // 카톡 일반 채팅 오탐 방지: 카톡은 쇼핑몰 키워드 없으면 무시
                if (pkg == "com.kakao.talk") return
                mall = "카드/간편결제"
            }
        }

        // 금액 및 통화 추출
        var price = 0.0
        val usdM = Regex("(?:US\\$|\\$|USD)\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)", RegexOption.IGNORE_CASE).find(full)
        val cnyM = Regex("(?:CN¥|CNY|¥|￥)\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)", RegexOption.IGNORE_CASE).find(full)
        val krwM = Regex("([0-9][0-9,]{2,})\\s*원").find(full)
        when {
            usdM != null -> {
                currency = "USD"
                price = usdM.groupValues[1].replace(",", "").toDoubleOrNull() ?: 0.0
            }
            cnyM != null -> {
                currency = "CNY"
                price = cnyM.groupValues[1].replace(",", "").toDoubleOrNull() ?: 0.0
            }
            krwM != null -> {
                currency = "KRW"
                price = krwM.groupValues[1].replace(",", "").toDoubleOrNull() ?: 0.0
            }
        }
        val fx = when (currency) {
            "USD" -> 1450.0
            "CNY" -> 200.0
            else -> 1.0
        }
        val krwPrice = (price * fx).roundToInt()

        // 배송 상태 판별
        val status = when {
            low.contains("취소") || low.contains("환불") || low.contains("반품") -> "반품/취소"
            low.contains("배송완료") || low.contains("배송 완료") || low.contains("도착") || low.contains("delivered") -> "도착완료"
            low.contains("통관") || low.contains("세관") -> "통관중"
            low.contains("배송시작") || low.contains("배송 시작") || low.contains("출고") || low.contains("발송") || low.contains("shipped") -> "배송중"
            else -> "배송준비"
        }

        // 운송장 추출
        val trackM = Regex("(?:운송장|송장|등기|tracking)\\s*[:#]?\\s*([A-Za-z0-9\\-]{8,24})", RegexOption.IGNORE_CASE).find(full)
        val trackingNo = trackM?.groupValues?.getOrNull(1).orEmpty()

        // 상품명 정리
        val cleanedTitle = nText
            .replace(Regex("\\[(?:Web발신|국외발신|쿠팡|네이버페이|알림)\\]"), " ")
            .replace(Regex("([0-9][0-9,]{2,}\\s*원|(?:US\\$|\\$|¥)[0-9.,]+)"), " ")
            .replace(Regex("(주문이\\s*완료되었습니다|결제가\\s*완료되었습니다|배송이\\s*시작되었습니다|도착했습니다)\\.?"), " ")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '-', '·', ':', '|', ',')
            .ifBlank { nTitle.ifBlank { "$mall 자동기록 주문" } }
            .take(140)

        val item = JSONObject().apply {
            put("title", cleanedTitle)
            put("mall", mall)
            put("region", region)
            put("price", price)
            put("currency", currency)
            put("krw_price", krwPrice)
            put("purchase_date", PurchaseDbHelper.todayStr())
            put("tracking_no", trackingNo)
            put("delivery_status", status)
            put("memo", "🔔 알림 자동기록: ${nTitle.take(40)}")
        }

        val db = PurchaseDbHelper(applicationContext)
        val (imp, upd, _) = db.insertBatchDedup(JSONArray().put(item), "notification")
        db.close()

        if (imp > 0 || upd > 0) {
            sendBroadcast(Intent(ACTION_PURCHASE_UPDATED).setPackage(packageName))
        }
    }
}
