package com.whatdidibuy.app

/**
 * 6대 쇼핑몰(쿠팡·네이버페이·11번가·G마켓·알리익스프레스·테무) 인앱 WebView 과거 주문내역 추출기.
 * 사용자가 직접 로그인해서 보고 있는 현재 화면의 DOM에서 상품명·이미지·가격·구매일·링크를 추출합니다.
 */
object MallExtractors {

    data class MallPreset(
        val key: String,
        val name: String,
        val region: String,
        val defaultCurrency: String,
        val orderListUrl: String
    )

    val PRESETS = listOf(
        MallPreset("coupang", "쿠팡", "KR", "KRW", "https://mc.coupang.com/ssr/desktop/order/list"),
        MallPreset("naver", "네이버쇼핑", "KR", "KRW", "https://orders.pay.naver.com/home"),
        MallPreset("11st", "11번가", "KR", "KRW", "https://buy.11st.co.kr/my11st/order/OrderList.tmall"),
        MallPreset("gmarket", "G마켓", "KR", "KRW", "https://myg.gmarket.co.kr/"),
        MallPreset("aliexpress", "알리익스프레스", "CN", "USD", "https://www.aliexpress.com/p/order/index.html"),
        MallPreset("temu", "테무", "CN", "KRW", "https://www.temu.com/bgt_orders.html")
    )

    fun byKey(key: String): MallPreset = PRESETS.firstOrNull { it.key == key } ?: PRESETS.first()

    /**
     * 현재 WebView DOM에서 주문 항목(상품명, 가격, 통화, 날짜, 썸네일, 링크, 배송상태)을
     * JSON 배열 문자열로 반환하는 범용 + 쇼핑몰 맞춤 JS 추출 스크립트.
     */
    fun buildExtractorJs(preset: MallPreset): String {
        val mallEsc = preset.name.replace("'", "\\'")
        val regEsc = preset.region
        val defCurr = preset.defaultCurrency

        return """
        (function() {
          try {
            var MALL = '$mallEsc';
            var REGION = '$regEsc';
            var DEF_CURR = '$defCurr';
            var results = [];
            var seen = {};

            var NOISE = /^(배송조회|교환|반품|리뷰|장바구니|재구매|다시\s*구매|주문\s*상세|구매확정|배송완료|배송중|결제완료|문의|더보기|삭제|확인|취소|로켓배송|로켓와우|로켓프레시|track\s*order|buy\s*again|leave\s*feedback|add\s*to\s*cart|view\s*details)$/i;

            function parseDate(txt) {
              var m = txt.match(/(20\d{2})\s*[.\-\/년]\s*(\d{1,2})\s*[.\-\/월]\s*(\d{1,2})/);
              if (m) return m[1] + '-' + String(m[2]).padStart(2,'0') + '-' + String(m[3]).padStart(2,'0');
              var m2 = txt.match(/(?:^|\s)(2[0-9])\.\s*(\d{1,2})\.\s*(\d{1,2})(?!\d)/);
              if (m2) return '20' + m2[1] + '-' + String(m2[2]).padStart(2,'0') + '-' + String(m2[3]).padStart(2,'0');
              return '';
            }

            function parsePrice(txt) {
              var m;
              if ((m = txt.match(/(?:US\$|\$|USD)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)/i))) return { p: parseFloat(m[1].replace(/,/g,'')), c: 'USD' };
              if ((m = txt.match(/(?:CN¥|CNY|¥|￥)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)/i))) return { p: parseFloat(m[1].replace(/,/g,'')), c: 'CNY' };
              if ((m = txt.match(/(?:₩|KRW)\s*([0-9][0-9,]{2,})/i))) return { p: parseFloat(m[1].replace(/,/g,'')), c: 'KRW' };
              if ((m = txt.match(/([0-9][0-9,]{2,})\s*원/))) return { p: parseFloat(m[1].replace(/,/g,'')), c: 'KRW' };
              return { p: 0, c: DEF_CURR };
            }

            function parseStatus(txt) {
              if (/취소|반품|환불|cancel|refund/i.test(txt)) return '반품/취소';
              if (/통관|세관|customs/i.test(txt)) return '통관중';
              if (/배송중|배송\s*중|출고|발송|shipped|in\s*transit/i.test(txt)) return '배송중';
              if (/배송준비|상품준비|결제완료|to\s*ship/i.test(txt)) return '배송준비';
              return '도착완료';
            }

            var today = new Date().toISOString().slice(0,10);

            // 전략 1: 이미지 + 링크 + 가격이 함께 있는 카드 블록 탐색 (쿠팡·네이버·알리·테무·11번가·G마켓 공통)
            var imgs = Array.from(document.querySelectorAll('img')).filter(function(im) {
              var r = im.getBoundingClientRect();
              return r.width >= 44 && r.height >= 44 && r.width <= 260 && r.height <= 260 && im.src && im.src.indexOf('http') === 0;
            });

            imgs.forEach(function(im) {
              var box = im.parentElement;
              for (var d = 0; d < 6 && box; d++) {
                var txt = (box.innerText || '').trim();
                var px = parsePrice(txt);
                if (px.p > 0 && txt.length >= 12 && txt.length <= 900) {
                  // 상위 컨테이너에서 날짜 찾기
                  var pdate = parseDate(txt);
                  var anc = box.parentElement;
                  for (var u = 0; u < 5 && !pdate && anc; u++) {
                    pdate = parseDate(anc.innerText || '');
                    anc = anc.parentElement;
                  }
                  if (!pdate) pdate = today;

                  // 상품명 후보 뽑기
                  var lines = txt.split(/\n+/).map(function(s){ return s.trim(); }).filter(function(s){
                    if (s.length < 4 || s.length > 160) return false;
                    if (NOISE.test(s)) return false;
                    if (/^[\d\s.,:\/\-()~+원₩$¥%개xX×]+$/.test(s)) return false;
                    if (/^\d{4}[.\-\/]\d{1,2}[.\-\/]\d{1,2}/.test(s) && s.length < 22) return false;
                    return true;
                  });
                  var title = lines.length ? lines.reduce(function(a,b){ return b.length > a.length ? b : a; }, lines[0]) : (im.alt || '').trim();
                  if (!title || title.length < 3) break;

                  // 상품 링크 찾기
                  var aEl = box.querySelector('a[href*="http"], a[href^="/"]');
                  var url = aEl ? aEl.href : '';

                  var key = pdate + '|' + title.slice(0,18) + '|' + px.p;
                  if (!seen[key]) {
                    seen[key] = true;
                    var fx = px.c === 'USD' ? 1450 : (px.c === 'CNY' ? 200 : 1);
                    results.push({
                      title: title.slice(0, 160),
                      mall: MALL,
                      region: REGION,
                      price: px.p,
                      currency: px.c,
                      krw_price: Math.round(px.p * fx),
                      purchase_date: pdate,
                      delivery_status: parseStatus(txt),
                      product_url: url,
                      thumbnail_url: im.src,
                      memo: '📥 ' + MALL + ' 앱내 불러오기'
                    });
                  }
                  break;
                }
                box = box.parentElement;
              }
            });

            return JSON.stringify(results);
          } catch (e) {
            return JSON.stringify({ error: String(e) });
          }
        })();
        """.trimIndent()
    }
}
