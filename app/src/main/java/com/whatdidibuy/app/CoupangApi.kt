package com.whatdidibuy.app

/**
 * v1.0.4: 쿠팡 주문목록 JSON API 자동 수집 스크립트(WebView 내부에서 same-origin fetch).
 *
 * - 엔드포인트: `https://mc.coupang.com/ssr/api/myorders/model`
 *   (쿠팡 주문목록 페이지 `https://mc.coupang.com/ssr/desktop/order/list`가 사용하는 내부 API.
 *    2026-12-23 비로그인 상태에서 경로 존재를 직접 확인: HTTP 400 JSON `/myorders/model`.
 *    공개 참고 구현(eolma-exporter)도 같은 경로를 `requestYear`, `pageIndex`, `size=10`으로 호출하고
 *    응답의 `orderList`, `hasNext`, `nextPageIndex`, `nextYear`, `pageIndex`, `size`, `partial`을 사용함.)
 * - 로그인 쿠키 재사용: WebView 안에서 `fetch(url, { credentials: 'include' })`만 호출하며
 *   쿠키·토큰·개인정보를 읽거나 외부 서버로 보내지 않습니다. 소스에 계정 데이터 하드코딩 없음.
 * - 진행 상황은 `window.__wdbCoupangState`에 기록하고 Kotlin이 주기적으로 읽어 상태바에 표시합니다.
 * - 실패(401/403/비정상 응답/형식 변경/네트워크 오류) 시 Kotlin이 기존 DOM 추출기로 폴백합니다.
 */
object CoupangApi {

    const val ENDPOINT_PATH = "/ssr/api/myorders/model"
    const val PAGE_SIZE = 10
    const val MAX_PAGES = 25
    const val MAX_YEARS = 6
    const val REQUEST_TIMEOUT_MS = 15_000

    /**
     * 비동기 수집을 시작하고 즉시 `{"started":true}`(또는 오류) JSON 문자열을 반환한다.
     * 진행/결과는 `window.__wdbCoupangState`에서 읽는다.
     */
    fun buildStartJs(): String = """
(function() {
  try {
    if (window.__wdbCoupangRunning) {
      return JSON.stringify({ started: false, error: '이미 불러오는 중입니다' });
    }
    window.__wdbCoupangRunning = true;
    window.__wdbCoupangCancel = false;
    var MAX_PAGES = $MAX_PAGES;
    var MAX_YEARS = $MAX_YEARS;
    var PAGE_SIZE = $PAGE_SIZE;
    var REQUEST_TIMEOUT_MS = $REQUEST_TIMEOUT_MS;
    var MALL = '쿠팡';

    var state = window.__wdbCoupangState = {
      status: 'running',
      page: 0,
      pages: 0,
      count: 0,
      items: [],
      error: '',
      note: '',
      stopped: false,
      startedAt: Date.now()
    };

    function pad2(n) { return (n < 10 ? '0' : '') + n; }

    function todayKst() {
      var k = new Date(Date.now() + 9 * 3600 * 1000);
      return k.getUTCFullYear() + '-' + pad2(k.getUTCMonth() + 1) + '-' + pad2(k.getUTCDate());
    }

    function dateFromValue(v) {
      if (v === null || v === undefined || v === '') return '';
      var d;
      if (typeof v === 'number' || /^\d{10,}$/.test(String(v))) {
        var num = Number(v);
        if (!isFinite(num)) return '';
        if (num < 1e12) num = num * 1000;
        d = new Date(num);
      } else {
        var s = String(v);
        var m = s.match(/^(\d{4})[.\-\/](\d{1,2})[.\-\/](\d{1,2})/);
        if (m) return m[1] + '-' + pad2(parseInt(m[2], 10)) + '-' + pad2(parseInt(m[3], 10));
        d = new Date(s);
      }
      if (isNaN(d.getTime())) return '';
      var k = new Date(d.getTime() + 9 * 3600 * 1000);
      return k.getUTCFullYear() + '-' + pad2(k.getUTCMonth() + 1) + '-' + pad2(k.getUTCDate());
    }

    var STATUS_MAP = {
      'ACCEPT': '배송준비',
      'PAYMENT_COMPLETED': '배송준비',
      '결제완료': '배송준비',
      'INSTRUCT': '배송준비',
      'PREPARING': '배송준비',
      '상품준비중': '배송준비',
      '상품준비': '배송준비',
      'DEPARTURE': '배송중',
      'DELIVERING': '배송중',
      '배송시작': '배송중',
      '배송중': '배송중',
      'FINAL_DELIVERY': '도착완료',
      '배송완료': '도착완료',
      'NONE_TRACKING': '도착완료',
      'RETURN_REQUEST': '반품/취소',
      'RETURN_COMPLETE': '반품/취소',
      'CANCEL_COMPLETE': '반품/취소',
      'CANCELED': '반품/취소',
      'CANCELLED': '반품/취소',
      '취소완료': '반품/취소',
      '반품완료': '반품/취소',
      '반품신청': '반품/취소'
    };

    function mapStatus(raw) {
      var s = String(raw || '').trim();
      if (!s) return '';
      if (STATUS_MAP[s]) return STATUS_MAP[s];
      var up = s.toUpperCase();
      if (STATUS_MAP[up]) return STATUS_MAP[up];
      if (/취소|반품|환불|CANCEL|RETURN|REFUND/i.test(s)) return '반품/취소';
      if (/배송\s*완료|도착\s*완료|FINAL_DELIVERY|DELIVERED/i.test(s)) return '도착완료';
      if (/배송\s*중|배송\s*시작|출고|DELIVER|DEPARTURE|SHIPPED/i.test(s)) return '배송중';
      if (/준비|결제|ACCEPT|INSTRUCT|PAYMENT|PREPAR/i.test(s)) return '배송준비';
      return '';
    }

    function pickStatus(codes) {
      var mapped = [];
      for (var i = 0; i < codes.length; i++) {
        var m = mapStatus(codes[i]);
        if (m && mapped.indexOf(m) < 0) mapped.push(m);
      }
      if (!mapped.length) return '';
      if (mapped.indexOf('배송준비') >= 0) return '배송준비';
      if (mapped.indexOf('배송중') >= 0) return '배송중';
      if (mapped.indexOf('도착완료') >= 0) return '도착완료';
      return '반품/취소';
    }

    function firstString(obj, keys) {
      if (!obj || typeof obj !== 'object') return '';
      for (var i = 0; i < keys.length; i++) {
        var v = obj[keys[i]];
        if (typeof v === 'string' && v.trim()) return v.trim();
      }
      return '';
    }

    function toNumber(v) {
      if (typeof v === 'number') return isFinite(v) ? v : 0;
      if (typeof v === 'string') {
        var m = v.replace(/,/g, '').match(/-?\d+(?:\.\d+)?/);
        return m ? parseFloat(m[0]) : 0;
      }
      if (v && typeof v === 'object') {
        var alt = [v.amount, v.value, v.price, v.total, v.salePrice, v.finalPrice];
        for (var i = 0; i < alt.length; i++) {
          var n = toNumber(alt[i]);
          if (n > 0) return n;
        }
      }
      return 0;
    }

    var PRICE_KEYS = ['salePrice','finalPrice','paymentPrice','orderPrice','productPrice','sellPrice','discountedPrice','totalPrice','price','unitPrice','amount','totalProductPrice'];
    function getPrice(p) {
      if (!p || typeof p !== 'object') return 0;
      for (var i = 0; i < PRICE_KEYS.length; i++) {
        var v = p[PRICE_KEYS[i]];
        if (v !== undefined && v !== null) {
          var n = toNumber(v);
          if (n > 0) return n;
        }
      }
      var keys = Object.keys(p);
      for (var j = 0; j < keys.length; j++) {
        var k = keys[j].toLowerCase();
        if (k.indexOf('price') >= 0 && typeof p[keys[j]] !== 'object') {
          var n2 = toNumber(p[keys[j]]);
          if (n2 > 0) return n2;
        }
      }
      return 0;
    }

    var TITLE_KEYS = ['productName','vendorItemName','displayName','itemName','productTitle','sellerProductName','orderItemName','name','title'];
    function getTitle(o) {
      if (!o || typeof o !== 'object') return '';
      var t = firstString(o, TITLE_KEYS);
      if (!t && o.product && typeof o.product === 'object') t = firstString(o.product, TITLE_KEYS);
      return t;
    }

    function getQuantity(p) {
      if (!p || typeof p !== 'object') return 1;
      var keys = ['quantity','qty','count','productCount','orderCount','shippingCount'];
      for (var i = 0; i < keys.length; i++) {
        var v = p[keys[i]];
        if (v !== undefined && v !== null) {
          var n = toNumber(v);
          if (n >= 1) return Math.round(n);
        }
      }
      return 1;
    }

    function getImage(p) {
      if (!p || typeof p !== 'object') return '';
      var keys = ['imageUrl','thumbnailUrl','productImageUrl','thumbUrl','image','thumb','productImage','imagePath'];
      for (var i = 0; i < keys.length; i++) {
        var v = p[keys[i]];
        if (typeof v === 'string' && /^https?:\/\//.test(v)) return v;
        if (v && typeof v === 'object') {
          var u = v.url || v.imageUrl || v.src || v.path;
          if (typeof u === 'string' && /^https?:\/\//.test(u)) return u;
        }
      }
      return '';
    }

    function getProductUrl(p) {
      if (!p || typeof p !== 'object') return '';
      var keys = ['productUrl','productLink','landingUrl','linkUrl','url'];
      for (var i = 0; i < keys.length; i++) {
        var v = p[keys[i]];
        if (typeof v === 'string' && /^https?:\/\//.test(v)) return v;
      }
      var pid = p.productId != null ? p.productId : (p.product && p.product.productId);
      if (pid != null && /\d/.test(String(pid))) {
        var u = 'https://www.coupang.com/vp/products/' + String(pid);
        var vid = p.vendorItemId != null ? p.vendorItemId : (p.product && p.product.vendorItemId);
        if (vid != null && /\d/.test(String(vid))) u += '?vendorItemId=' + String(vid);
        return u;
      }
      return '';
    }

    function looksLikeProduct(o) {
      if (!o || typeof o !== 'object' || Array.isArray(o)) return false;
      if (!getTitle(o)) return false;
      if (getPrice(o) > 0) return true;
      if (getImage(o)) return true;
      if (o.productId != null || o.vendorItemId != null || o.productItemId != null) return true;
      return false;
    }

    function collectProductArrays(obj, depth) {
      var out = [];
      if (!obj || typeof obj !== 'object') return out;
      var keys = Object.keys(obj);
      for (var i = 0; i < keys.length; i++) {
        var k = keys[i];
        if (k === 'deliveryGroupList' || k === 'deliveryGroups') continue;
        var v = obj[k];
        if (Array.isArray(v)) {
          var hits = 0;
          for (var j = 0; j < v.length && j < 5; j++) {
            if (looksLikeProduct(v[j])) hits++;
          }
          if (hits > 0) out.push(v);
        } else if (depth > 0 && v && typeof v === 'object') {
          var nested = collectProductArrays(v, depth - 1);
          for (var n = 0; n < nested.length; n++) out.push(nested[n]);
        }
      }
      return out;
    }

    function makeRow(p, order, date, orderNo, status) {
      var title = getTitle(p);
      if (!title || title.length < 2) return null;
      var nested = (p && p.product && typeof p.product === 'object') ? p.product : null;
      var price = getPrice(p);
      if (!price && nested) price = getPrice(nested);
      var img = getImage(p);
      if (!img && nested) img = getImage(nested);
      var url = getProductUrl(p);
      if (!url && nested) url = getProductUrl(nested);
      var currency = (typeof p.currency === 'string' && p.currency.trim()) ? p.currency.trim().toUpperCase() : 'KRW';
      var fx = currency === 'USD' ? 1450 : (currency === 'CNY' ? 200 : (currency === 'JPY' ? 9.5 : 1));
      return {
        title: title.slice(0, 160),
        mall: MALL,
        region: 'KR',
        price: price,
        currency: currency,
        krw_price: Math.round(price * fx),
        quantity: getQuantity(p),
        purchase_date: date || todayKst(),
        order_no: orderNo,
        delivery_status: status || '도착완료',
        product_url: url,
        thumbnail_url: img,
        memo: '📥 쿠팡 API 불러오기'
      };
    }

    function extractRows(order) {
      var rows = [];
      if (!order || typeof order !== 'object') return rows;
      var date = dateFromValue(order.orderedAt || order.orderDate || order.orderedDate || order.paidAt || order.paymentDate || order.createdAt);
      var orderNo = order.orderId != null ? String(order.orderId) : (order.orderNo != null ? String(order.orderNo) : (order.orderNumber != null ? String(order.orderNumber) : ''));
      var groups = [];
      if (Array.isArray(order.deliveryGroupList)) groups = order.deliveryGroupList;
      else if (Array.isArray(order.deliveryGroups)) groups = order.deliveryGroups;

      var groupCodes = [];
      for (var g = 0; g < groups.length; g++) {
        var grp = groups[g];
        var code = '';
        if (grp && grp.groupStatus && typeof grp.groupStatus === 'object') {
          code = grp.groupStatus.status || grp.groupStatus.statusCode || grp.groupStatus.code || '';
        }
        if (!code && grp) code = grp.status || grp.deliveryStatus || '';
        groupCodes.push(code);
      }
      var allStatus = order.allCanceled ? '반품/취소' : pickStatus(groupCodes);
      var made = 0;

      for (var gi = 0; gi < groups.length; gi++) {
        var grpItem = groups[gi];
        if (!grpItem || typeof grpItem !== 'object') continue;
        var gStatus = order.allCanceled ? '반품/취소' : (mapStatus(groupCodes[gi]) || allStatus);
        var arrays = collectProductArrays(grpItem, 2);
        var groupMade = 0;
        for (var ai = 0; ai < arrays.length; ai++) {
          var arr = arrays[ai];
          for (var pi = 0; pi < arr.length; pi++) {
            var p = arr[pi];
            if (!looksLikeProduct(p)) continue;
            var row = makeRow(p, order, date || dateFromValue(p.orderedAt || p.orderDate), orderNo, gStatus);
            if (row) { rows.push(row); groupMade++; made++; }
          }
        }
        if (!groupMade && looksLikeProduct(grpItem)) {
          var gr = makeRow(grpItem, order, date, orderNo, gStatus);
          if (gr) { rows.push(gr); made++; }
        }
      }

      if (!made) {
        var topArrays = collectProductArrays(order, 1);
        for (var ta = 0; ta < topArrays.length; ta++) {
          var tarr = topArrays[ta];
          for (var tp = 0; tp < tarr.length; tp++) {
            if (!looksLikeProduct(tarr[tp])) continue;
            var tr = makeRow(tarr[tp], order, date, orderNo, allStatus);
            if (tr) { rows.push(tr); made++; }
          }
        }
      }

      if (!made) {
        var title = firstString(order, ['title','orderTitle','productName','name']);
        var price = getPrice(order);
        if (!price) price = toNumber(order.totalProductPrice != null ? order.totalProductPrice : order.orderPrice);
        if (title && title.length >= 2) {
          var summary = makeRow({ title: title, price: price, quantity: order.quantity || order.productCount || 1 }, order, date, orderNo, allStatus);
          if (summary) { rows.push(summary); made++; }
        }
      }
      return rows;
    }

    function errorText(code) {
      if (code === 'AUTH_401' || code === 'AUTH_403') return '인증 거부(' + code + ')';
      if (code === 'HTML_RESPONSE') return '로그인/HTML 응답';
      if (code === 'SCHEMA_CHANGED') return '응답 형식 변경';
      if (code === 'JSON_PARSE') return 'JSON 해석 실패';
      if (code.indexOf('NETWORK_ERROR') === 0) return '네트워크 오류';
      if (code.indexOf('HTTP_') === 0) return 'HTTP ' + code.slice(5);
      return String(code || '알 수 없는 오류');
    }

    (async function run() {
      var year = new Date().getFullYear();
      var pageIndex = 0;
      var minYear = year - (MAX_YEARS - 1);
      var visited = {};
      var seen = {};
      try {
        while (state.pages < MAX_PAGES) {
          if (window.__wdbCoupangCancel) { state.stopped = true; state.note = '사용자 중지'; break; }
          var key = year + ':' + pageIndex;
          if (visited[key]) { state.note = '같은 페이지가 반복되어 중지'; break; }
          visited[key] = 1;

          var url = '/ssr/api/myorders/model?requestYear=' + encodeURIComponent(year) +
                    '&pageIndex=' + encodeURIComponent(pageIndex) + '&size=' + PAGE_SIZE;
          var res = null;
          var controller = null;
          try {
            if (typeof AbortController === 'function') {
              controller = new AbortController();
              window.__wdbCoupangAbort = controller;
            }
            var timer = setTimeout(function() {
              try { if (controller) controller.abort(); } catch (e) {}
            }, REQUEST_TIMEOUT_MS);
            try {
              res = await fetch(url, {
                credentials: 'include',
                headers: { 'Accept': 'application/json' },
                signal: controller ? controller.signal : undefined
              });
            } finally {
              clearTimeout(timer);
            }
          } catch (fetchErr) {
            if (window.__wdbCoupangCancel) { state.stopped = true; state.note = '사용자 중지'; }
            else { state.error = 'NETWORK_ERROR'; }
            break;
          } finally {
            window.__wdbCoupangAbort = null;
          }

          if (!res) { state.error = 'NO_RESPONSE'; break; }
          if (window.__wdbCoupangCancel) { state.stopped = true; state.note = '사용자 중지'; break; }
          if (res.status === 401 || res.status === 403) { state.error = 'AUTH_' + res.status; break; }
          if (!res.ok) { state.error = 'HTTP_' + res.status; break; }

          var text = await res.text();
          if (/^\s*</.test(text)) { state.error = 'HTML_RESPONSE'; break; }
          var json = null;
          try { json = JSON.parse(text); } catch (parseErr) { state.error = 'JSON_PARSE'; break; }
          if (!json || typeof json !== 'object') { state.error = 'SCHEMA_CHANGED'; break; }

          var body = (json.data && typeof json.data === 'object' && !Array.isArray(json.data)) ? json.data : json;
          var orders = Array.isArray(body.orderList) ? body.orderList : (Array.isArray(json.orderList) ? json.orderList : null);
          if (!orders) { state.error = 'SCHEMA_CHANGED'; break; }

          state.pages = state.pages + 1;
          state.page = pageIndex;

          var pageRows = 0;
          for (var oi = 0; oi < orders.length; oi++) {
            var rows = extractRows(orders[oi]);
            for (var ri = 0; ri < rows.length; ri++) {
              var row = rows[ri];
              var rkey = (row.order_no || '') + '|' + row.title.toLowerCase().replace(/\s+/g, '') + '|' + row.price + '|' + row.purchase_date;
              if (seen[rkey]) continue;
              seen[rkey] = 1;
              state.items.push(row);
              pageRows++;
            }
          }
          state.count = state.items.length;

          var hasNext = body.hasNext !== undefined ? !!body.hasNext : (json.hasNext !== undefined ? !!json.hasNext : false);
          var nextPage = body.nextPageIndex !== undefined ? body.nextPageIndex : json.nextPageIndex;
          var nextYear = body.nextYear !== undefined ? body.nextYear : json.nextYear;
          var cursorOk = false;
          if (hasNext && nextPage !== null && nextPage !== undefined && nextYear !== null && nextYear !== undefined) {
            nextPage = Number(nextPage);
            nextYear = Number(nextYear);
            cursorOk = isFinite(nextPage) && isFinite(nextYear) && nextPage >= 0;
          }

          if (!orders.length) {
            // 주문이 없는 연도 페이지: 다음 커서가 있으면 계속 진행한다
            if (!cursorOk) { state.note = '빈 페이지'; break; }
          } else if (pageRows === 0) {
            state.note = '새 상품이 없는 페이지';
            break;
          } else if (!cursorOk) {
            if (hasNext) state.note = '다음 페이지 정보 이상';
            break;
          }

          if (cursorOk) {
            if (nextYear < minYear) { state.note = '최근 ' + MAX_YEARS + '년 범위까지 불러옴'; break; }
            if (nextYear > year) { state.note = '연도 정보 이상'; break; }
            if (nextYear === year && nextPage === pageIndex) { state.note = '같은 페이지가 반복되어 중지'; break; }
            year = nextYear;
            pageIndex = nextPage;
          } else {
            break;
          }
        }
        if (state.pages >= MAX_PAGES) state.note = '최대 ' + MAX_PAGES + '페이지까지 불러옴';
        if (state.error) {
          if (state.items.length > 0) {
            state.status = 'done';
            state.note = '일부 구간 오류(' + errorText(state.error) + ') — 부분 결과';
          } else {
            state.status = 'error';
          }
        } else {
          state.status = 'done';
        }
      } catch (e) {
        state.error = String(e && e.message ? e.message : e);
        if (state.items.length > 0) {
          state.status = 'done';
          state.note = '일부 오류 — 부분 결과';
        } else {
          state.status = 'error';
        }
      } finally {
        window.__wdbCoupangRunning = false;
        try {
          window.__wdbCoupangLastError = state.error || '';
        } catch (e2) {}
      }
    })();

    return JSON.stringify({ started: true });
  } catch (e) {
    try { window.__wdbCoupangRunning = false; } catch (e1) {}
    return JSON.stringify({ started: false, error: String(e) });
  }
})();
""".trimIndent()

    /** 진행/결과 상태를 JSON 문자열로 반환한다(완료 시 items 포함). */
    fun buildStateJs(): String = """
(function() {
  try {
    var s = window.__wdbCoupangState;
    if (!s) return JSON.stringify({ status: 'none' });
    if (s.status === 'running') {
      return JSON.stringify({ status: 'running', page: s.page, pages: s.pages, count: s.count });
    }
    return JSON.stringify({
      status: s.status,
      page: s.page,
      pages: s.pages,
      count: s.count,
      error: s.error || '',
      note: s.note || '',
      stopped: !!s.stopped,
      items: s.items || []
    });
  } catch (e) {
    return JSON.stringify({ status: 'error', error: String(e) });
  }
})();
""".trimIndent()

    /** 진행 중인 수집을 중지하고 현재 페이지까지 모은 결과를 부분 결과로 돌려준다. */
    fun buildCancelJs(): String = """
(function() {
  try {
    window.__wdbCoupangCancel = true;
    if (window.__wdbCoupangAbort && typeof window.__wdbCoupangAbort.abort === 'function') {
      window.__wdbCoupangAbort.abort();
    }
    return JSON.stringify({ cancelled: true });
  } catch (e) {
    return JSON.stringify({ cancelled: false, error: String(e) });
  }
})();
""".trimIndent()

    /** JS 상태의 오류 코드를 사람이 읽기 쉬운 짧은 사유로 바꾼다. */
    fun friendlyError(code: String): String {
        val c = code.trim()
        return when {
            c == "AUTH_401" || c == "AUTH_403" -> "인증 거부($c)"
            c == "HTML_RESPONSE" -> "로그인/HTML 응답"
            c == "SCHEMA_CHANGED" -> "응답 형식 변경"
            c == "JSON_PARSE" -> "JSON 해석 실패"
            c.startsWith("NETWORK_ERROR") -> "네트워크 오류"
            c.startsWith("HTTP_") -> "HTTP ${c.removePrefix("HTTP_")}"
            c.isBlank() -> "응답 없음"
            else -> c
        }
    }
}
