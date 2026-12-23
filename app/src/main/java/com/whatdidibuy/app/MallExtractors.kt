package com.whatdidibuy.app

/**
 * 6대 쇼핑몰(쿠팡·네이버페이·11번가·G마켓·알리익스프레스·테무) 인앱 WebView 과거 주문내역 추출기.
 * 사용자가 직접 로그인해서 보고 있는 현재 화면의 DOM에서 상품명·이미지·가격·구매일·링크를 추출합니다.
 *
 * v1.0.1:
 *  - 추천/광고/이벤트/혜택/최근 본 상품 같은 비주문 섹션을 class·id·aria-label·data-*·섹션 제목으로 걸러냅니다.
 *    (주문 행 본문에 "포인트 결제", "네이버페이 포인트 적립" 같은 문구가 있어도 카드 자체는 버리지 않습니다.)
 *  - 주문/결제 흔적(결제완료·배송완료·주문상세 링크 등)이 있는 카드만 추출합니다.
 *  - 네이버는 실제 구매일자(YYYY.MM.DD 등)가 없으면 후보를 버립니다(오늘 날짜로 대충 채우지 않음).
 *  - 제목 후보에서 "N원 적립", "배송비", "구매확정 완료", "리뷰 작성" 같은 잡음 문구를 제외합니다.
 *  - 배송상태 매핑을 정리(결제완료→배송준비, 배송중→배송중, 배송완료/구매확정→도착완료, 취소/반품/환불→반품/취소).
 *  - 주문 URL·제목·가격·날짜 기준 중복 제거로 같은 주문 카드가 여러 번 저장되지 않게 합니다.
 *
 * v1.0.3:
 *  - 알리익스프레스 주문목록 URL을 현재 리다이렉트되는 주소(ko.aliexpress.com/s/order/index)로 갱신.
 *
 * v1.0.4:
 *  - G마켓 주문목록 URL 수정: myg.gmarket.co.kr(NXDOMAIN) → my.gmarket.co.kr.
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
        MallPreset("gmarket", "G마켓", "KR", "KRW", "https://my.gmarket.co.kr/"),
        MallPreset("aliexpress", "알리익스프레스", "CN", "USD", "https://ko.aliexpress.com/s/order/index"),
        MallPreset("temu", "테무", "CN", "KRW", "https://www.temu.com/bgt_orders.html")
    )

    fun byKey(key: String): MallPreset = PRESETS.firstOrNull { it.key == key } ?: PRESETS.first()

    /**
     * 현재 WebView DOM에서 주문 항목(상품명, 가격, 통화, 날짜, 썸네일, 링크, 배송상태)을
     * JSON 배열 문자열로 반환하는 범용 + 쇼핑몰 맞춤 JS 추출 스크립트.
     */
    fun buildExtractorJs(preset: MallPreset): String {
        val mallEsc = preset.name.replace("'", "\\'")
        val keyEsc = preset.key.replace("'", "\\'")
        val regEsc = preset.region
        val defCurr = preset.defaultCurrency

        return """
        (function() {
          try {
            var MALL = '$mallEsc';
            var PRESET_KEY = '$keyEsc';
            var REGION = '$regEsc';
            var DEF_CURR = '$defCurr';
            var IS_NAVER = PRESET_KEY === 'naver';
            var results = [];
            var seen = {};
            var today = new Date().toISOString().slice(0, 10);

            // ---- 제목 후보에서 제외할 잡음 문구 (버튼·상태·적립·배송비·날짜 등) ----
            var NOISE_TITLE = /^(배송조회|교환|반품|리뷰|장바구니|재구매|다시\s*구매|주문\s*상세|주문\s*상세보기|주문상세|결제\s*상세|결제상세|구매확정|구매확정\s*완료|구매확정하기|배송완료|배송중|배송준비|결제완료|취소완료|주문취소|반품완료|반품\s*신청|교환\s*신청|환불\s*신청|문의|더보기|삭제|확인|취소|로켓배송|로켓와우|로켓프레시|track\s*order|buy\s*again|leave\s*feedback|add\s*to\s*cart|view\s*details)$/i;
            var STATUS_WORD = /^(결제완료|배송완료|배송중|배송준비|배송준비중|상품준비중|상품준비|구매확정|구매확정\s*완료|취소완료|주문취소|반품완료|교환완료|반품\/교환|배송조회|주문\s*상세|주문상세|결제\s*상세|영수증|거래명세서)$/;

            // ---- 주문/결제 흔적 신호 (카드 본문 텍스트 또는 링크 URL) ----
            var ORDER_TEXT_RE = /결제\s*완료|결제완료|배송\s*완료|배송완료|배송\s*중|배송중|배송\s*준비|배송준비|상품\s*준비\s*중|상품준비중|구매\s*확정|구매확정|주문\s*상세|주문상세|결제\s*상세|결제상세|영수증|거래명세서|주문\s*취소|주문취소|취소\s*완료|취소완료|반품\s*완료|반품완료|반품\s*신청|환불\s*신청|환불\s*완료|환불완료|교환\s*신청|교환\s*완료|배송\s*조회|배송조회|재구매|리뷰\s*쓰기|리뷰\s*작성|다시\s*구매|구매확정하기|주문\s*번호|주문번호/;
            var ORDER_URL_RE = /orders\.pay\.naver\.com\/(?:order|orderdetail|orderDetail|home\/order)|orderNumber|payOrderId|orderNo=|order_no=|orderId=|payment-history|paymentHistory|payment_history|receipt|거래명세서|order[-_]?detail|orderDetail|\/detail/i;

            // ---- 주문이 아닌 섹션 표시 (class·id·aria-label·role·data-* 속성만 검사. 본문 텍스트의 '포인트/적립/혜택'은 검사하지 않음) ----
            var ATTR_NOISE_HARD = /(?:^|[^a-z0-9])(recommend\w*|recommand\w*|curation\w*|similar\w*|popular\w*|banner\w*|promotion\w*|promo\w*|event\w*|advert\w*|advertisement\w*|ads?|aside\w*|footer\w*|gnb\w*|lnb\w*|snb\w*|nav|navbar|navigation|nav[_-]\w*|shopping[_-]?live|live)(?:$|[^a-z0-9])/;
            var ATTR_NOISE_SOFT = /(?:^|[^a-z0-9])(recent\w*|point(?!er)\w*|coupon\w*|benefit\w*)(?:$|[^a-z0-9])/;
            var ORDER_ATTR_GUARD = /(?:^|[^a-z0-9])(order\w*|purchase\w*|buy\w*|payment\w*|receipt\w*|pay[_-]?(?:order|list|history|detail)\w*)(?:$|[^a-z0-9])|주문|결제|구매/;
            var KOREAN_NOISE = /추천|함께본|많이본|비슷한|맞춤|최근본|광고|이벤트|혜택|포인트|쿠폰|적립|할인특가|장바구니|찜|쇼핑라이브|베스트/;
            var KOREAN_HEAD_NOISE = /추천|함께\s*본|많이\s*본|비슷한|맞춤|최근\s*본|광고|이벤트|혜택|포인트|쿠폰|적립|할인\s*특가|장바구니|찜|쇼핑\s*라이브|베스트/;
            var ORDER_HEAD_GUARD = /주문|결제\s*내역|결제\s*수단|배송|구매\s*내역|영수증|취소|반품|교환/;
            var BAD_IMG = /logo|avatar|profile|badge|sprite|spacer|blank|pixel|emoji|favicon|ico_|_ico|icon/i;

            function pad2(n) { return (n < 10 ? '0' : '') + n; }

            function parseDate(txt) {
              var t = String(txt || '');
              var m = t.match(/(20\d{2})\s*[.\-\/년]\s*(\d{1,2})\s*[.\-\/월]\s*(\d{1,2})/);
              if (m) {
                var mo = parseInt(m[2], 10), da = parseInt(m[3], 10);
                if (mo >= 1 && mo <= 12 && da >= 1 && da <= 31) return m[1] + '-' + pad2(mo) + '-' + pad2(da);
              }
              var m2 = t.match(/(?:^|\s|[^\d])(2[0-9])\s*[.\-]\s*(\d{1,2})\s*[.\-]\s*(\d{1,2})(?!\d)/);
              if (m2) {
                var mo2 = parseInt(m2[2], 10), da2 = parseInt(m2[3], 10);
                if (mo2 >= 1 && mo2 <= 12 && da2 >= 1 && da2 <= 31) return '20' + m2[1] + '-' + pad2(mo2) + '-' + pad2(da2);
              }
              return '';
            }

            function parsePrice(txt) {
              var t = String(txt || '');
              var m;
              if ((m = t.match(/(?:US\$|USD|\$)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)/i))) return { p: parseFloat(m[1].replace(/,/g, '')), c: 'USD' };
              if ((m = t.match(/(?:CN¥|CNY|¥|￥)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)/i))) return { p: parseFloat(m[1].replace(/,/g, '')), c: 'CNY' };
              if ((m = t.match(/(?:₩|KRW)\s*([0-9][0-9,]{2,})/i))) return { p: parseFloat(m[1].replace(/,/g, '')), c: 'KRW' };
              // 'N원' 중 적립/할인/쿠폰/배송비 금액은 상품가가 아니므로 건너뛴다
              var re = /([0-9][0-9,]{2,})\s*원/g;
              var mm;
              while ((mm = re.exec(t)) !== null) {
                var after = t.slice(re.lastIndex, re.lastIndex + 10);
                var before = t.slice(Math.max(0, mm.index - 12), mm.index);
                if (/^\s*(적립|할인|쿠폰|포인트|캐시|페이백)/.test(after)) continue;
                if (/(적립|할인|쿠폰|포인트|배송비|배송\s*비|캐시|페이백)\s*[:：]?\s*$/.test(before)) continue;
                return { p: parseFloat(mm[1].replace(/,/g, '')), c: 'KRW' };
              }
              return { p: 0, c: DEF_CURR };
            }

            function parseStatus(txt) {
              var t = String(txt || '');
              if (/취소\s*완료|취소\s*접수|반품\s*완료|반품\s*접수|환불\s*완료|환불\s*처리|교환\s*완료|cancel(?:l)?ed|refunded/i.test(t)) return '반품/취소';
              if (/통관|세관|customs/i.test(t)) return '통관중';
              if (/구매\s*확정|구매확정/.test(t)) return '도착완료';
              if (/배송\s*완료|배송완료|수령\s*완료|도착\s*완료|delivered/i.test(t)) return '도착완료';
              if (/배송\s*중|배송중|출고|발송|shipped|in\s*transit/i.test(t)) return '배송중';
              if (/배송\s*준비|배송준비|상품\s*준비|상품준비|결제\s*완료|결제완료|to\s*ship/i.test(t)) return '배송준비';
              if (/주문\s*취소/.test(t)) return '반품/취소';
              return '도착완료';
            }

            function isNoiseLine(s) {
              if (!s) return true;
              var t = String(s).replace(/\s+/g, ' ').trim();
              if (t.length < 4) return true;
              if (NOISE_TITLE.test(t)) return true;
              if (STATUS_WORD.test(t)) return true;
              if (/^[\d\s.,:\/~+\-()\[\]{}%원₩\$¥×xX개]+$/.test(t)) return true;
              if (/^[\d,]+\s*(?:원|P|%)/.test(t) && t.length <= 16) return true;
              if (/^최대\s*[\d,]+\s*(?:원|P|%)\s*(?:적립|할인|쿠폰)?$/.test(t)) return true;
              if (/^(네이버페이|네이버\s*페이|N\s*pay|Npay|포인트|쿠폰|적립|혜택|광고|AD|N\s*원\s*적립)$/i.test(t)) return true;
              if (/^(네이버페이|N\s*pay)\s*(포인트|머니)?\s*[\d,]*\s*(원|P)?\s*(결제|적립|사용|충전|할인)?$/.test(t)) return true;
              if (/^(총\s*)?(결제\s*금액|상품\s*금액|할인\s*금액|합계\s*금액|총\s*금액|적립\s*금액|결제\s*예정\s*금액)/.test(t)) return true;
              if (/^주문\s*번호|^주문번호|^주문\s*일자|^주문\s*일시|^결제\s*일시|^결제\s*수단|^결제\s*방법|^운송장|^택배사|^배송\s*비|^배송비/.test(t)) return true;
              if (/^\d{2,4}[.\-\/]\d{1,2}[.\-\/]\d{1,2}/.test(t) && t.length <= 26) return true;
              if (/^(구매확정|리뷰|배송|주문|결제|취소|반품|교환|재구매|다시\s*구매|영수증|거래명세서|문의|신고|도움말|혜택|적립|포인트|쿠폰|상세보기|주문\s*상세|주문상세)\s*(완료|하기|작성|쓰기|보기|상세|상세보기|내역|신청|조회|받기)?$/.test(t)) return true;
              // 버튼 글자들이 줄바꿈 없이 붙어 한 줄이 된 경우 (예: "리뷰 작성주문 상세")
              if (/^(?:주문\s*상세(?:보기)?|주문상세|결제\s*상세|리뷰\s*작성|리뷰\s*쓰기|재구매|다시\s*구매|장바구니|배송\s*조회|구매확정(?:하기)?|반품\s*신청|교환\s*신청|취소|문의|영수증|거래명세서|삭제|확인|더보기|교환|반품|리뷰)+$/.test(t)) return true;
              return false;
            }

            function pickTitle(lines, img) {
              var best = '', bestScore = -1;
              for (var i = 0; i < lines.length; i++) {
                var t = lines[i].replace(/\s+/g, ' ').trim();
                if (t.length > 160) continue;
                if (isNoiseLine(t)) continue;
                var score = Math.min(t.length, 60) + 10;
                if (/[가-힣a-zA-Z]/.test(t)) score += 10;
                if (/원|₩|\$|¥/.test(t)) score -= 20;
                if (/\d{4,}/.test(t)) score -= 10;
                if (/^(옵션|수량|사이즈|컬러|색상)/.test(t)) score -= 12;
                if (/주문\s*상세|주문상세|결제\s*상세|리뷰\s*작성|리뷰\s*쓰기|다시\s*구매|재구매|장바구니|배송\s*조회|구매확정|영수증/.test(t)) score -= 30;
                if (score > bestScore) { bestScore = score; best = t; }
              }
              if (!best) {
                var alt = String(img.alt || '').replace(/\s+/g, ' ').trim();
                if (alt.length >= 4 && alt.length <= 160 && !isNoiseLine(alt)) best = alt;
              }
              return best;
            }

            function getAttrBlob(el) {
              var s = '';
              var cls = el.getAttribute ? el.getAttribute('class') : '';
              if (cls) s += ' ' + cls;
              if (el.id) s += ' ' + el.id;
              var al = el.getAttribute ? el.getAttribute('aria-label') : '';
              if (al) s += ' ' + al;
              var role = el.getAttribute ? el.getAttribute('role') : '';
              if (role) s += ' ' + role;
              if (el.attributes) {
                for (var i = 0; i < el.attributes.length; i++) {
                  var a = el.attributes[i];
                  var nm = a.name || '';
                  if (nm.indexOf('data-') === 0 && nm.indexOf('data-v-') !== 0 && nm.indexOf('data-emotion') !== 0) {
                    s += ' ' + nm + ' ' + (a.value || '');
                  }
                }
              }
              return s.toLowerCase();
            }

            function hasHeaderToken(el) {
              var cls = (el.getAttribute ? el.getAttribute('class') : '') || '';
              var parts = cls.toLowerCase().split(/\s+/);
              for (var i = 0; i < parts.length; i++) {
                var p = parts[i];
                if (!p) continue;
                if (p === 'header' || p.indexOf('header-') === 0 || p.indexOf('header_') === 0 || p.indexOf('headerbar') === 0 || p.indexOf('headerwrap') === 0 || p.indexOf('headerinner') === 0) return true;
              }
              var id = String(el.id || '').toLowerCase();
              if (id === 'header' || id.indexOf('header') === 0) return true;
              var al = String((el.getAttribute ? el.getAttribute('aria-label') : '') || '').toLowerCase();
              if (/^(전체\s*)?헤더|사이트\s*헤더|상단\s*헤더|global\s*nav|site\s*header/.test(al)) return true;
              var role = String((el.getAttribute ? el.getAttribute('role') : '') || '').toLowerCase();
              if (role === 'banner' || role === 'navigation' || role === 'contentinfo') return true;
              return false;
            }

            function hasNoiseAttr(el) {
              if (el.__wdbNoise === 1) return true;
              if (el.__wdbNoise === 0) return false;
              var s = getAttrBlob(el);
              var noise = false;
              if (s) {
                if (ATTR_NOISE_HARD.test(s)) noise = true;
                else if (ATTR_NOISE_SOFT.test(s) && !ORDER_ATTR_GUARD.test(s)) noise = true;
                else if (KOREAN_NOISE.test(s.replace(/\s+/g, '')) && !ORDER_ATTR_GUARD.test(s)) noise = true;
                else if (hasHeaderToken(el)) noise = true;
              }
              el.__wdbNoise = noise ? 1 : 0;
              return noise;
            }

            function inNoiseSection(el) {
              var cur = el;
              var guard = 0;
              while (cur && cur.nodeType === 1 && cur !== document.body && cur !== document.documentElement && guard < 16) {
                var tag = (cur.tagName || '').toLowerCase();
                if (tag === 'nav' || tag === 'header' || tag === 'footer' || tag === 'aside') return true;
                if (hasNoiseAttr(cur)) return true;
                cur = cur.parentElement;
                guard++;
              }
              return false;
            }

            // 섹션 제목(h1~h4, strong)이 '최근 본 상품 / 함께 본 상품 / 추천 / 혜택' 등인지 미리 모아 둔다
            var noiseHeads = null;
            function getNoiseHeads() {
              if (noiseHeads) return noiseHeads;
              noiseHeads = [];
              var hs = document.querySelectorAll('h1,h2,h3,h4,strong');
              for (var i = 0; i < hs.length; i++) {
                var h = hs[i];
                var t = (h.innerText || h.textContent || '').replace(/\s+/g, ' ').trim();
                if (!t || t.length > 40) continue;
                if (ORDER_HEAD_GUARD.test(t)) continue;
                if ((h.tagName || '').toUpperCase() === 'STRONG') {
                  if (t.length > 24) continue;
                  if (h.closest && h.closest('a')) continue;
                  if (!/^(최근\s*본|함께\s*본|많이\s*본|추천|비슷한|맞춤|오늘의\s*혜택|혜택|포인트|쿠폰|적립|할인\s*특가|쇼핑\s*라이브|베스트|광고)/.test(t)) continue;
                  noiseHeads.push(h);
                } else {
                  if (!KOREAN_HEAD_NOISE.test(t) && !/recommend|similar|popular|recent|banner|promotion|event|benefit|point|coupon/i.test(t)) continue;
                  noiseHeads.push(h);
                }
              }
              return noiseHeads;
            }

            function textOutside(container, excl) {
              var full = textOf(container);
              var own = excl ? textOf(excl) : '';
              if (!own) return full;
              var idx = full.indexOf(own);
              if (idx < 0) return full;
              return full.slice(0, idx) + full.slice(idx + own.length);
            }

            function headingApplies(h, im, excl) {
              var a = im.parentElement;
              while (a && a !== document.documentElement) {
                if (a.contains(h)) {
                  if (a === document.body) return false;
                  // 후보 카드 자신의 본문은 빼고, 이 섹션에 주문 흔적이 있는지 본다 (페이지 전체 컨테이너 오매칭 방지)
                  var t = textOutside(a, excl);
                  if (t.length > 5000) return false;
                  if (ORDER_TEXT_RE.test(t)) return false;
                  var oh = a.querySelectorAll('h1,h2,h3,h4');
                  for (var i = 0; i < oh.length; i++) {
                    var ot = (oh[i].innerText || oh[i].textContent || '').trim();
                    if (/주문\s*내역|주문내역|결제\s*내역|구매\s*내역|주문\s*목록|배송\s*조회|최근\s*주문/.test(ot)) return false;
                  }
                  return true;
                }
                a = a.parentElement;
              }
              return false;
            }

            function underNoiseHeading(im, excl) {
              var hs = getNoiseHeads();
              if (!hs.length) return false;
              for (var i = 0; i < hs.length; i++) {
                var h = hs[i];
                // 문서 순서상 후보 이미지보다 앞에 있는 제목만 그 섹션의 제목으로 본다
                if (!(h.compareDocumentPosition(im) & 4)) continue;
                if (headingApplies(h, im, excl)) return true;
              }
              return false;
            }

            function textOf(el) {
              if (!el) return '';
              var t = el.innerText;
              if (typeof t !== 'string') t = el.textContent || '';
              return t;
            }

            function hasOrderUrl(el) {
              if (!el || !el.querySelectorAll) return false;
              var as = el.querySelectorAll('a[href]');
              for (var i = 0; i < as.length; i++) {
                var h = as[i].href || '';
                if (h && ORDER_URL_RE.test(h)) return true;
              }
              return false;
            }

            function pickUrl(el) {
              if (!el || !el.querySelectorAll) return '';
              var as = el.querySelectorAll('a[href]');
              var first = '';
              for (var i = 0; i < as.length; i++) {
                var h = as[i].href || '';
                if (!h || h.indexOf('javascript:') === 0 || h.indexOf('#') === 0) continue;
                if (ORDER_URL_RE.test(h)) return h;
                if (!first && h.indexOf('http') === 0) first = h;
              }
              if (!first && el.tagName && el.tagName.toLowerCase() === 'a' && el.href) first = el.href;
              return first || '';
            }

            function parseOrderNo(txt, url) {
              var m;
              if (url && (m = String(url).match(/[?&#](?:orderNumber|orderNo|order_no|orderId|payOrderId|no)=([A-Za-z0-9_-]{6,})/))) return m[1];
              if ((m = String(txt || '').match(/주문\s*번호\s*[:：]?\s*([0-9A-Za-z-]{8,})/))) return m[1];
              return '';
            }

            function normTitle(s) {
              return String(s || '').toLowerCase().replace(/[^0-9a-z가-힣]/g, '').slice(0, 40);
            }

            function normUrl(u) {
              if (!u) return '';
              try {
                var x = new URL(u, location.href);
                return (x.hostname || '') + x.pathname.replace(/\/+$/, '');
              } catch (e) {
                return String(u).split('#')[0].split('?')[0];
              }
            }

            function countPriceHits(t) {
              var s = String(t || '');
              var re = /([0-9][0-9,]{2,})\s*원/g;
              var mm, n = 0;
              while ((mm = re.exec(s)) !== null) {
                var after = s.slice(re.lastIndex, re.lastIndex + 10);
                var before = s.slice(Math.max(0, mm.index - 12), mm.index);
                if (/^\s*(적립|할인|쿠폰|포인트|캐시|페이백)/.test(after)) continue;
                if (/(적립|할인|쿠폰|포인트|배송비|배송\s*비|캐시|페이백)\s*[:：]?\s*$/.test(before)) continue;
                n++;
              }
              return n;
            }

            // 카드 자체에 주문 신호가 없어도, 같은 날짜 헤더를 공유하는 주문 그룹(한 주문에 여러 상품)이면 주문으로 본다
            function groupSignal(startEl, pdate) {
              var a = startEl;
              var u = 0;
              while (a && a !== document.body && a !== document.documentElement && u < 6) {
                var t = textOf(a);
                if (t.length > 2500) break;
                if (parseDate(t) === pdate && countPriceHits(t) <= 4) {
                  if (ORDER_TEXT_RE.test(t) || hasOrderUrl(a)) return a;
                }
                a = a.parentElement;
                u++;
              }
              return null;
            }

            function findDate(startEl) {
              var d = parseDate(textOf(startEl));
              if (d) return d;
              // 주문 그룹 헤더(앞 형제)부터 찾는다. 다른 주문 카드의 날짜를 잘못 가져오지 않기 위해
              // 형제 블록 → (다른 가격 항목이 없는) 공통 조상 순으로만 본다.
              var child = startEl;
              var anc = startEl.parentElement;
              var u = 0;
              while (anc && anc !== document.body && anc !== document.documentElement && u < 6) {
                var sib = child.previousElementSibling;
                var sc = 0;
                while (sib && sc < 6) {
                  var st = textOf(sib);
                  if (st.length > 1500) break;
                  if (st.length <= 800 && (countPriceHits(st) === 0 || !sib.querySelector('img'))) { d = parseDate(st); if (d) return d; }
                  sib = sib.previousElementSibling;
                  sc++;
                }
                var nsib = child.nextElementSibling;
                var nc = 0;
                while (nsib && nc < 3) {
                  var nt = textOf(nsib);
                  if (nt.length > 300) break;
                  if (countPriceHits(nt) === 0) { d = parseDate(nt); if (d) return d; }
                  nsib = nsib.nextElementSibling;
                  nc++;
                }
                child = anc;
                anc = anc.parentElement;
                u++;
              }
              var fa = startEl.parentElement;
              var fu = 0;
              while (fa && fa !== document.body && fa !== document.documentElement && fu < 5) {
                var ft = textOf(fa);
                if (ft.length > 2000) break;
                if (countPriceHits(ft) <= 1) { d = parseDate(ft); if (d) return d; }
                fa = fa.parentElement;
                fu++;
              }
              return '';
            }

            var imgs = Array.prototype.slice.call(document.querySelectorAll('img')).filter(function(im) {
              if (!im.src || im.src.indexOf('http') !== 0) return false;
              var r = im.getBoundingClientRect();
              if (!(r.width >= 44 && r.height >= 44 && r.width <= 260 && r.height <= 260)) return false;
              var cls = String((im.getAttribute && im.getAttribute('class')) || '');
              var alt = String(im.alt || '');
              var src = String(im.src || '');
              if (BAD_IMG.test(cls) || BAD_IMG.test(alt) || BAD_IMG.test(src)) return false;
              return true;
            });

            imgs.forEach(function(im) {
              try {
                if (inNoiseSection(im)) return;

                // 1) 이미지에서 위로 올라가며 가격이 있는 가장 가까운 박스(상품 가격 영역)를 찾는다
                var priceBox = null, px = null;
                var box = im.parentElement;
                for (var d = 0; d < 7 && box && box !== document.body && box !== document.documentElement; d++) {
                  if (box.__wdbSeenPrice) return;
                  var t = textOf(box).trim();
                  if (t.length > 2000) break;
                  var p = parsePrice(t);
                  if (p.p > 0 && t.length >= 12) { priceBox = box; px = p; break; }
                  box = box.parentElement;
                }
                if (!priceBox) return;
                if (underNoiseHeading(im, priceBox)) return;

                // 2) 주문/결제 흔적이 있는 가장 가까운 상위 박스 = 주문 카드
                var card = null;
                var c = priceBox;
                for (var k = 0; k < 3 && c && c !== document.body && c !== document.documentElement; k++) {
                  var ct = textOf(c);
                  if (ct.length > 4000) break;
                  if (countPriceHits(ct) > 1) break;
                  if (ORDER_TEXT_RE.test(ct) || hasOrderUrl(c)) { card = c; break; }
                  c = c.parentElement;
                }

                var signal = !!card;
                var useEl = card || priceBox;

                // 3) 날짜: 카드 → 상위(주문 그룹 헤더) 순으로 탐색. 네이버는 날짜가 없으면 후보를 버린다
                var pdate = findDate(useEl);
                if (IS_NAVER) {
                  if (!signal && pdate) {
                    var gs = groupSignal(priceBox, pdate);
                    if (gs) { signal = true; useEl = gs; }
                  }
                  if (!signal) return;
                  if (!pdate) return;
                } else {
                  if (!pdate && !signal) return;
                  if (!pdate) pdate = today;
                }

                // 4) 제목: 가격 영역 → 카드 순으로 후보를 뽑고 잡음 줄은 거른다
                var pLines = textOf(priceBox).split(/\n+/).map(function(s) { return s.trim(); }).filter(function(s) { return s.length > 0; });
                var title = pickTitle(pLines, im);
                if (!title && card) {
                  var cLines = textOf(card).split(/\n+/).map(function(s) { return s.trim(); }).filter(function(s) { return s.length > 0; });
                  title = pickTitle(cLines, im);
                }
                if (!title || title.length < 3) return;

                // 5) 링크·주문번호 (가격 영역 → 카드 → 상위 2단계 순)
                var url = pickUrl(priceBox);
                if (!url && card) url = pickUrl(card);
                if (!url) {
                  var ua = useEl.parentElement;
                  for (var z = 0; z < 2 && ua && ua !== document.body; z++) {
                    url = pickUrl(ua);
                    if (url) break;
                    ua = ua.parentElement;
                  }
                }
                var orderNo = parseOrderNo(textOf(useEl), url);

                // 6) 중복 제거: 정규화된 주문 URL(또는 주문번호) + 제목 + 가격 + 날짜
                var key = (orderNo || normUrl(url) || '') + '|' + normTitle(title) + '|' + px.p + '|' + pdate;
                if (seen[key]) { priceBox.__wdbSeenPrice = true; return; }
                seen[key] = true;
                priceBox.__wdbSeenPrice = true;

                // 카드 본문에 상태 문구가 없으면 가까운 주문 그룹 컨테이너의 상태 문구를 본다 (배송상태 표시가 그룹 헤더에만 있는 경우)
                var statusTxt = textOf(useEl);
                if (!/구매\s*확정|구매확정|배송\s*완료|배송완료|도착\s*완료|수령\s*완료|배송\s*중|배송중|배송\s*준비|배송준비|결제\s*완료|결제완료|취소\s*완료|반품\s*완료|환불\s*완료|교환\s*완료|통관/i.test(statusTxt)) {
                  var sa = useEl.parentElement;
                  var su = 0;
                  while (sa && sa !== document.body && sa !== document.documentElement && su < 4) {
                    var stx = textOf(sa);
                    if (stx.length > 2500) break;
                    if (ORDER_TEXT_RE.test(stx) && countPriceHits(stx) <= 6) { statusTxt = stx; break; }
                    sa = sa.parentElement;
                    su++;
                  }
                }

                var fx = px.c === 'USD' ? 1450 : (px.c === 'CNY' ? 200 : 1);
                results.push({
                  title: title.slice(0, 160),
                  mall: MALL,
                  region: REGION,
                  price: px.p,
                  currency: px.c,
                  krw_price: Math.round(px.p * fx),
                  purchase_date: pdate,
                  order_no: orderNo,
                  delivery_status: parseStatus(statusTxt),
                  product_url: url,
                  thumbnail_url: im.src,
                  memo: '📥 ' + MALL + ' 앱내 불러오기'
                });
              } catch (e) {}
            });

            return JSON.stringify(results);
          } catch (e) {
            return JSON.stringify({ error: String(e) });
          }
        })();
        """.trimIndent()
    }
}
