# 내가 뭘 샀지? (Android App)

비번·이메일 연동·CSV 없이 일반인이 10초 만에 쓰는 **국내 + 중국직구 통합 구매내역 검색 안드로이드 앱**.

## 핵심 기능
1. **🔔 알림 자동 기록 (`ShoppingNotificationListener.kt`)**
   - 앱 설치 후 알림 접근 권한 스위치 1번만 켜면, 쿠팡·네이버·11번가·G마켓·알리·테무·무신사·올리브영·당근·카톡 알림톡·카드사 결제/배송 알림이 뜰 때마다 자동 저장.
2. **📥 과거 주문내역 한 방 불러오기 (`OrderImporterActivity.kt` + `MallExtractors.kt`)**
   - 쿠팡·네이버페이·11번가·G마켓·알리익스프레스·테무 주문목록을 인앱 브라우저로 열어 본인이 간편로그인 → 하단 **`✨ 이 화면 주문내역 가져오기`** 버튼 1번으로 화면의 상품명·사진·가격·구매일·재구매 링크 일괄 저장.
3. **📤 쇼핑몰 앱에서 `공유 → 내가 뭘 샀지?` (`MainActivity.kt`)**
   - 어느 쇼핑몰 앱에서든 공유 버튼 1번으로 2초 저장.
4. **🔍 초성(`ㅊㅈㄱ`) · 한글 · 별칭 통합 검색 (`PurchaseDbHelper.kt`)**
   - 100% 기기 내 SQLite 저장 (서버 비용 0원, 개인정보 외부 전송 없음).

## 설치용 APK 뽑는 방법 (2가지 중 편한 것)
### 방법 1: GitHub 무료 자동 빌드 (PC에 Android Studio 설치 불필요!)
1. GitHub에 새 저장소를 만들고 이 폴더 전체를 올립니다.
2. 저장소 상단 **`Actions` → `Build Android APK (내가 뭘 샀지?)` → `Run workflow`** 클릭.
3. 약 2분 뒤 하단 **`Artifacts → WhatDidIBuy-debug-apk`** 를 다운로드해서 안드로이드 폰에 설치!

### 방법 2: PC Android Studio에서 바로 빌드
1. Android Studio에서 이 폴더(`whatdidibuy_android`)를 엽니다.
2. **`Build → Build Bundle(s) / APK(s) → Build APK(s)`** 클릭.
