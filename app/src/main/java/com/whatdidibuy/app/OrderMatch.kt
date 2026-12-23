package com.whatdidibuy.app

/**
 * v1.0.4: 감지된 주문과 이미 저장된 주문의 중복 판정 순수 로직.
 * Android 의존성이 없어 JVM에서 그대로 단위 테스트할 수 있습니다.
 *
 * 규칙:
 *  1) 두 항목 모두 주문번호가 있으면: 같은 주문번호 + 상품명 일치일 때만 같은 항목.
 *     (같은 주문번호라도 상품이 여러 개면 상품명으로 구분)
 *  2) 주문번호가 없거나 한쪽에만 있으면: 같은 몰 + 같은 날짜 + 상품명 일치
 *     (+ 양쪽 금액이 모두 있으면 금액도 같아야 함).
 *  3) 상품명은 소문자/한글/숫자만 남겨 정규화한 뒤 앞 14글자까지 비교한다
 *     (옵션 표기·공백·쉼표 차이를 흡수).
 */
object OrderMatch {

    private val NON_WORD = Regex("[^0-9a-z가-힣]")

    fun normTitle(s: String?): String =
        (s ?: "").lowercase().replace(NON_WORD, "")

    fun titlesMatch(a: String?, b: String?): Boolean {
        val na = normTitle(a)
        val nb = normTitle(b)
        if (na.isEmpty() || nb.isEmpty()) return false
        if (na == nb) return na.length >= 2
        if (na.length < 4 || nb.length < 4) return false
        val n = minOf(na.length, nb.length, 14)
        if (n < 6) return false
        return na.take(n) == nb.take(n)
    }

    fun isDuplicate(
        mall: String,
        title: String,
        date: String,
        krw: Int,
        orderNo: String,
        rowMall: String,
        rowTitle: String,
        rowDate: String,
        rowKrw: Int,
        rowOrderNo: String
    ): Boolean {
        if (mall.trim().lowercase() != rowMall.trim().lowercase()) return false
        val a = orderNo.trim()
        val b = rowOrderNo.trim()
        if (a.isNotEmpty() && b.isNotEmpty()) {
            // 양쪽 주문번호가 있으면 주문번호가 같고 상품명이 맞을 때만 같은 주문 항목
            if (a == b) return titlesMatch(title, rowTitle)
            return false
        }
        // 주문번호가 없거나 한쪽만 있으면 날짜 + 상품명(+금액)으로 대조
        if (rowDate.trim().take(10) != date.trim().take(10)) return false
        if (!titlesMatch(title, rowTitle)) return false
        if (krw > 0 && rowKrw > 0 && krw != rowKrw) return false
        return true
    }
}
