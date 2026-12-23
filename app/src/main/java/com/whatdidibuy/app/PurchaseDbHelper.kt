package com.whatdidibuy.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class PurchaseDbHelper(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    /** v1.0.4: 중복 대조용으로 읽어 둔 기존 구매 행. */
    data class MatchRow(
        val id: Long,
        val title: String,
        val mall: String,
        val date: String,
        val krw: Int,
        val orderNo: String,
        val status: String,
        val tracking: String,
        val url: String,
        val thumb: String
    )

    companion object {
        private const val DB_NAME = "whatdidibuy.db"
        private const val DB_VERSION = 1

        private val CHOSUNG = charArrayOf(
            'ㄱ', 'ㄲ', 'ㄴ', 'ㄷ', 'ㄸ', 'ㄹ', 'ㅁ', 'ㅂ', 'ㅃ',
            'ㅅ', 'ㅆ', 'ㅇ', 'ㅈ', 'ㅉ', 'ㅊ', 'ㅋ', 'ㅌ', 'ㅍ', 'ㅎ'
        )
        private val CHOSUNG_SET = CHOSUNG.toSet()

        private val FX_DEFAULT = mapOf(
            "KRW" to 1.0,
            "USD" to 1450.0,
            "CNY" to 200.0,
            "JPY" to 9.5
        )

        private val STATUS_RANK = mapOf(
            "배송준비" to 1,
            "배송중" to 2,
            "통관중" to 3,
            "도착완료" to 4,
            "반품/취소" to 5
        )

        fun toChosung(text: String?): String {
            if (text.isNullOrBlank()) return ""
            val sb = StringBuilder()
            for (ch in text) {
                val code = ch.code
                if (code in 0xAC00..0xD7A3) {
                    sb.append(CHOSUNG[(code - 0xAC00) / 588])
                } else if (!ch.isWhitespace()) {
                    sb.append(ch.lowercaseChar())
                }
            }
            return sb.toString()
        }

        fun todayStr(): String = SimpleDateFormat("yyyy-MM-dd", Locale.KOREA).format(Date())
        fun nowStr(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date())

        fun guessRegion(mall: String): String {
            return when (mall.trim()) {
                "알리익스프레스", "알리", "테무", "타오바오", "티몰", "1688", "쉬인" -> "CN"
                "아마존", "아이허브" -> "GLOBAL"
                else -> "KR"
            }
        }

        fun guessCategory(text: String): String {
            val low = text.lowercase(Locale.ROOT)
            val rules = listOf(
                "전자기기" to listOf("충전기", "케이블", "어댑터", "보조배터리", "이어폰", "헤드폰", "키보드", "마우스", "모니터", "ssd", "usb", "허브", "거치대", "맥세이프", "아이폰", "갤럭시", "케이스", "필름", "스마트워치", "스피커", "노트북", "태블릿", "공유기", "멀티탭"),
                "생활용품" to listOf("휴지", "물티슈", "세제", "섬유유연제", "칫솔", "치약", "샴푸", "수건", "건전지", "필터", "방향제", "청소", "수납", "정리함", "우산", "텀블러", "종이컵"),
                "패션/잡화" to listOf("티셔츠", "면티", "맨투맨", "후드", "바지", "청바지", "자켓", "패딩", "신발", "운동화", "양말", "가방", "지갑", "모자", "안경", "시계"),
                "식품/영양제" to listOf("햇반", "라면", "생수", "우유", "커피", "원두", "닭가슴살", "단백질", "비타민", "오메가", "유산균", "영양제", "과자", "김치", "만두", "사이다", "콜라", "음료", "잼"),
                "가전/인테리어" to listOf("선풍기", "가습기", "청소기", "공기청정기", "드라이기", "에어프라이어", "조명", "무드등", "스탠드", "커튼", "이불", "베개", "의자", "책상"),
                "캠핑/취미" to listOf("캠핑", "텐트", "랜턴", "체어", "버너", "낚시", "자전거", "등산", "헬스", "골프", "닌텐도", "레고"),
                "뷰티/건강" to listOf("선크림", "로션", "스킨", "크림", "세럼", "마스크팩", "향수", "면도기", "렌즈", "마사지")
            )
            for ((cat, kws) in rules) {
                if (kws.any { low.contains(it) }) return cat
            }
            return "기타"
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE purchases (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                alias TEXT DEFAULT '',
                title TEXT NOT NULL,
                mall TEXT NOT NULL DEFAULT '기타',
                region TEXT NOT NULL DEFAULT 'KR',
                category TEXT NOT NULL DEFAULT '기타',
                price REAL NOT NULL DEFAULT 0,
                currency TEXT NOT NULL DEFAULT 'KRW',
                krw_price INTEGER NOT NULL DEFAULT 0,
                quantity INTEGER NOT NULL DEFAULT 1,
                purchase_date TEXT NOT NULL,
                order_no TEXT DEFAULT '',
                tracking_no TEXT DEFAULT '',
                delivery_status TEXT NOT NULL DEFAULT '도착완료',
                product_url TEXT DEFAULT '',
                thumbnail_url TEXT DEFAULT '',
                memo TEXT DEFAULT '',
                is_favorite INTEGER NOT NULL DEFAULT 0,
                source_type TEXT NOT NULL DEFAULT 'manual',
                search_chosung TEXT DEFAULT '',
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_p_date ON purchases(purchase_date DESC)")
        db.execSQL("CREATE INDEX idx_p_mall ON purchases(mall)")
        db.execSQL("CREATE INDEX idx_p_region ON purchases(region)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 향후 마이그레이션용
    }

    private fun buildChosung(alias: String, title: String, mall: String, category: String, memo: String): String {
        return listOf(alias, title, mall, category, memo)
            .filter { it.isNotBlank() }
            .joinToString(" ") { toChosung(it) }
    }

    fun upsertFromJson(obj: JSONObject): Long {
        val db = writableDatabase
        val id = obj.optLong("id", 0L)
        val title = obj.optString("title", "").trim().ifBlank { obj.optString("alias", "").trim() }
        if (title.isBlank()) return -1L

        val alias = obj.optString("alias", "").trim()
        val mall = obj.optString("mall", "기타").trim().ifBlank { "기타" }
        val region = obj.optString("region", "").trim().uppercase(Locale.ROOT).let {
            if (it in setOf("KR", "CN", "GLOBAL")) it else guessRegion(mall)
        }
        val category = obj.optString("category", "").trim().ifBlank { guessCategory("$alias $title") }
        val currency = obj.optString("currency", "KRW").trim().uppercase(Locale.ROOT).let {
            if (it in FX_DEFAULT.keys) it else "KRW"
        }
        val price = obj.optDouble("price", 0.0).coerceAtLeast(0.0)
        val rawKrw = obj.optInt("krw_price", 0)
        val krwPrice = if (rawKrw > 0) rawKrw else (price * (FX_DEFAULT[currency] ?: 1.0)).roundToInt()
        val quantity = obj.optInt("quantity", 1).coerceAtLeast(1)
        val pdate = obj.optString("purchase_date", "").trim().take(10).ifBlank { todayStr() }
        val orderNo = obj.optString("order_no", "").trim()
        val trackingNo = obj.optString("tracking_no", "").trim()
        val status = obj.optString("delivery_status", "도착완료").trim().let {
            if (it in STATUS_RANK.keys) it else "도착완료"
        }
        val productUrl = obj.optString("product_url", "").trim()
        val thumbUrl = obj.optString("thumbnail_url", "").trim()
        val memo = obj.optString("memo", "").trim()
        val isFav = if (obj.optBoolean("is_favorite", false) || obj.optInt("is_favorite", 0) == 1) 1 else 0
        val sourceType = obj.optString("source_type", "manual").trim().ifBlank { "manual" }
        val now = nowStr()

        val cv = ContentValues().apply {
            put("alias", alias)
            put("title", title.take(200))
            put("mall", mall.take(40))
            put("region", region)
            put("category", category)
            put("price", price)
            put("currency", currency)
            put("krw_price", krwPrice)
            put("quantity", quantity)
            put("purchase_date", pdate)
            put("order_no", orderNo)
            put("tracking_no", trackingNo)
            put("delivery_status", status)
            put("product_url", productUrl)
            put("thumbnail_url", thumbUrl)
            put("memo", memo)
            put("is_favorite", isFav)
            put("source_type", sourceType)
            put("search_chosung", buildChosung(alias, title, mall, category, memo))
            put("updated_at", now)
        }

        return if (id > 0) {
            db.update("purchases", cv, "id = ?", arrayOf(id.toString()))
            id
        } else {
            cv.put("created_at", now)
            db.insert("purchases", null, cv)
        }
    }

    private fun loadMatchRows(db: SQLiteDatabase): MutableList<MatchRow> {
        val rows = ArrayList<MatchRow>()
        db.rawQuery(
            "SELECT id, title, mall, purchase_date, krw_price, order_no, delivery_status, tracking_no, product_url, thumbnail_url FROM purchases",
            null
        ).use { c ->
            while (c.moveToNext()) {
                rows.add(
                    MatchRow(
                        id = c.getLong(0),
                        title = c.getString(1) ?: "",
                        mall = c.getString(2) ?: "",
                        date = (c.getString(3) ?: "").take(10),
                        krw = c.getInt(4),
                        orderNo = c.getString(5) ?: "",
                        status = c.getString(6) ?: "",
                        tracking = c.getString(7) ?: "",
                        url = c.getString(8) ?: "",
                        thumb = c.getString(9) ?: ""
                    )
                )
            }
        }
        return rows
    }

    private fun itemKrw(obj: JSONObject): Int {
        val raw = obj.optInt("krw_price", 0)
        if (raw > 0) return raw
        val price = obj.optDouble("price", 0.0)
        if (price.isNaN() || price <= 0.0) return 0
        val currency = obj.optString("currency", "KRW").trim().uppercase(Locale.ROOT)
        val fx = FX_DEFAULT[currency] ?: 1.0
        return (price * fx).roundToInt()
    }

    private fun findMatch(obj: JSONObject, rows: List<MatchRow>): MatchRow? {
        val title = obj.optString("title", "").trim()
        if (title.length < 2) return null
        val mall = obj.optString("mall", "기타").trim().ifBlank { "기타" }
        val date = obj.optString("purchase_date", "").trim().take(10)
        val orderNo = obj.optString("order_no", "").trim()
        val krw = itemKrw(obj)
        for (r in rows) {
            if (OrderMatch.isDuplicate(mall, title, date, krw, orderNo, r.mall, r.title, r.date, r.krw, r.orderNo)) return r
        }
        return null
    }

    /**
     * v1.0.4: 감지된 주문 목록에서 "이미 저장된" 항목을 표시한다.
     * 반환 배열은 items와 같은 길이이고 true = 이미 저장됨(중복).
     * 판정 규칙은 insertBatchDedup과 동일한 OrderMatch를 사용한다.
     */
    fun existingFlags(items: JSONArray): BooleanArray {
        val n = items.length()
        val flags = BooleanArray(n)
        if (n == 0) return flags
        val rows = loadMatchRows(readableDatabase)
        for (i in 0 until n) {
            val obj = items.optJSONObject(i) ?: continue
            flags[i] = findMatch(obj, rows) != null
        }
        return flags
    }

    /**
     * 알림 자동수집 / 인앱 과거주문 불러오기용 중복방지 일괄 저장.
     * 반환: Triple(신규등록, 상태갱신, 중복스킵)
     * v1.0.4: SQL LIKE 대신 OrderMatch(주문번호+상품명, 없으면 몰+날짜+상품명+금액)로 통일해
     * 미리보기의 '이미 저장' 판정과 실제 저장 결과가 어긋나지 않게 한다.
     */
    fun insertBatchDedup(arr: JSONArray, sourceType: String): Triple<Int, Int, Int> {
        var imported = 0
        var updated = 0
        var skipped = 0
        val db = writableDatabase
        db.beginTransaction()
        try {
            val rows = loadMatchRows(db)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val title = obj.optString("title", "").trim()
                if (title.length < 2) {
                    skipped++
                    continue
                }
                val mall = obj.optString("mall", "기타").trim().ifBlank { "기타" }
                val pdate = obj.optString("purchase_date", "").trim().take(10).ifBlank { todayStr() }
                val orderNo = obj.optString("order_no", "").trim()
                val newStatus = obj.optString("delivery_status", "도착완료").trim()
                val newTrack = obj.optString("tracking_no", "").trim()
                val newUrl = obj.optString("product_url", "").trim()
                val newThumb = obj.optString("thumbnail_url", "").trim()
                val krwPrice = itemKrw(obj)

                val match = findMatch(obj, rows)
                if (match != null) {
                    val ups = ContentValues()
                    if ((STATUS_RANK[newStatus] ?: 0) > (STATUS_RANK[match.status] ?: 0)) {
                        ups.put("delivery_status", newStatus)
                    }
                    if (newTrack.isNotBlank() && match.tracking.isBlank()) ups.put("tracking_no", newTrack)
                    if (newUrl.isNotBlank() && match.url.isBlank()) ups.put("product_url", newUrl)
                    if (newThumb.isNotBlank() && match.thumb.isBlank()) ups.put("thumbnail_url", newThumb)
                    if (ups.size() > 0) {
                        ups.put("updated_at", nowStr())
                        db.update("purchases", ups, "id = ?", arrayOf(match.id.toString()))
                        updated++
                    } else {
                        skipped++
                    }
                    continue
                }

                obj.put("source_type", sourceType)
                val newId = upsertFromJson(obj)
                if (newId > 0) {
                    imported++
                    // 같은 배치 안에서도 중복 판정되도록 새 행을 목록에 반영
                    rows.add(
                        MatchRow(
                            id = newId,
                            title = title,
                            mall = mall,
                            date = pdate,
                            krw = krwPrice,
                            orderNo = orderNo,
                            status = newStatus,
                            tracking = newTrack,
                            url = newUrl,
                            thumb = newThumb
                        )
                    )
                } else {
                    skipped++
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return Triple(imported, updated, skipped)
    }

    fun deleteById(id: Long): Boolean {
        return writableDatabase.delete("purchases", "id = ?", arrayOf(id.toString())) > 0
    }

    fun patchFields(id: Long, status: String?, isFavorite: Int?): Boolean {
        val cv = ContentValues()
        if (!status.isNullOrBlank()) cv.put("delivery_status", status)
        if (isFavorite != null) cv.put("is_favorite", isFavorite)
        if (cv.size() == 0) return false
        cv.put("updated_at", nowStr())
        return writableDatabase.update("purchases", cv, "id = ?", arrayOf(id.toString())) > 0
    }

    fun queryPurchasesJson(
        q: String = "",
        region: String = "",
        delivery: String = "",
        favoriteOnly: Boolean = false,
        sort: String = "date_desc",
        limit: Int = 500
    ): String {
        val where = mutableListOf<String>()
        val args = mutableListOf<String>()

        if (region in setOf("KR", "CN", "GLOBAL")) {
            where.add("region = ?")
            args.add(region)
        }
        if (delivery == "IN_TRANSIT") {
            where.add("delivery_status IN ('배송준비', '배송중', '통관중')")
        } else if (delivery in STATUS_RANK.keys) {
            where.add("delivery_status = ?")
            args.add(delivery)
        }
        if (favoriteOnly) {
            where.add("is_favorite = 1")
        }

        val tokens = q.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        for (tok in tokens) {
            val likeRaw = "%$tok%"
            val hasChosung = tok.any { it in CHOSUNG_SET }
            if (hasChosung) {
                val likeCho = "%${toChosung(tok)}%"
                where.add("(alias LIKE ? OR title LIKE ? OR mall LIKE ? OR category LIKE ? OR memo LIKE ? OR order_no LIKE ? OR tracking_no LIKE ? OR search_chosung LIKE ?)")
                repeat(7) { args.add(likeRaw) }
                args.add(likeCho)
            } else {
                where.add("(alias LIKE ? OR title LIKE ? OR mall LIKE ? OR category LIKE ? OR memo LIKE ? OR order_no LIKE ? OR tracking_no LIKE ?)")
                repeat(7) { args.add(likeRaw) }
            }
        }

        val orderBy = when (sort) {
            "price_desc" -> "krw_price DESC, purchase_date DESC"
            "price_asc" -> "krw_price ASC, purchase_date DESC"
            "date_asc" -> "purchase_date ASC, id ASC"
            else -> "purchase_date DESC, id DESC"
        }

        val sql = buildString {
            append("SELECT * FROM purchases")
            if (where.isNotEmpty()) append(" WHERE ").append(where.joinToString(" AND "))
            append(" ORDER BY ").append(orderBy)
            if (limit > 0) append(" LIMIT ").append(limit)
        }

        val arr = JSONArray()
        readableDatabase.rawQuery(sql, args.toTypedArray()).use { c ->
            while (c.moveToNext()) {
                arr.put(JSONObject().apply {
                    put("id", c.getLong(c.getColumnIndexOrThrow("id")))
                    put("alias", c.getString(c.getColumnIndexOrThrow("alias")) ?: "")
                    put("title", c.getString(c.getColumnIndexOrThrow("title")) ?: "")
                    put("mall", c.getString(c.getColumnIndexOrThrow("mall")) ?: "")
                    put("region", c.getString(c.getColumnIndexOrThrow("region")) ?: "KR")
                    put("category", c.getString(c.getColumnIndexOrThrow("category")) ?: "기타")
                    put("price", c.getDouble(c.getColumnIndexOrThrow("price")))
                    put("currency", c.getString(c.getColumnIndexOrThrow("currency")) ?: "KRW")
                    put("krw_price", c.getInt(c.getColumnIndexOrThrow("krw_price")))
                    put("quantity", c.getInt(c.getColumnIndexOrThrow("quantity")))
                    put("purchase_date", c.getString(c.getColumnIndexOrThrow("purchase_date")) ?: "")
                    put("order_no", c.getString(c.getColumnIndexOrThrow("order_no")) ?: "")
                    put("tracking_no", c.getString(c.getColumnIndexOrThrow("tracking_no")) ?: "")
                    put("delivery_status", c.getString(c.getColumnIndexOrThrow("delivery_status")) ?: "도착완료")
                    put("product_url", c.getString(c.getColumnIndexOrThrow("product_url")) ?: "")
                    put("thumbnail_url", c.getString(c.getColumnIndexOrThrow("thumbnail_url")) ?: "")
                    put("memo", c.getString(c.getColumnIndexOrThrow("memo")) ?: "")
                    put("is_favorite", c.getInt(c.getColumnIndexOrThrow("is_favorite")) == 1)
                    put("source_type", c.getString(c.getColumnIndexOrThrow("source_type")) ?: "manual")
                })
            }
        }
        return arr.toString()
    }

    fun getStatsJson(): String {
        val db = readableDatabase
        val thisMonth = todayStr().take(7)
        val out = JSONObject()

        db.rawQuery(
            """
            SELECT COUNT(*),
                   COALESCE(SUM(CASE WHEN delivery_status != '반품/취소' THEN krw_price ELSE 0 END), 0),
                   COALESCE(SUM(CASE WHEN delivery_status IN ('배송준비','배송중','통관중') THEN 1 ELSE 0 END), 0),
                   COALESCE(SUM(CASE WHEN region = 'CN' AND delivery_status != '반품/취소' THEN krw_price ELSE 0 END), 0),
                   COALESCE(SUM(CASE WHEN substr(purchase_date,1,7) = ? AND delivery_status != '반품/취소' THEN krw_price ELSE 0 END), 0)
            FROM purchases
            """.trimIndent(),
            arrayOf(thisMonth)
        ).use { c ->
            if (c.moveToFirst()) {
                out.put("cnt", c.getInt(0))
                out.put("total_krw", c.getLong(1))
                out.put("in_transit_cnt", c.getInt(2))
                out.put("cn_krw", c.getLong(3))
                out.put("month_krw", c.getLong(4))
            }
        }

        val malls = JSONArray()
        db.rawQuery(
            "SELECT mall, region, COUNT(*), COALESCE(SUM(krw_price), 0) FROM purchases WHERE delivery_status != '반품/취소' GROUP BY mall, region ORDER BY 4 DESC LIMIT 8",
            null
        ).use { c ->
            while (c.moveToNext()) {
                malls.put(JSONObject().apply {
                    put("mall", c.getString(0))
                    put("region", c.getString(1))
                    put("cnt", c.getInt(2))
                    put("total_krw", c.getLong(3))
                })
            }
        }
        out.put("by_mall", malls)
        return out.toString()
    }
}
