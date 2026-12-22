# Keep JavascriptInterface bridge methods
-keepclassmembers class com.whatdidibuy.app.MainActivity$AndroidBridge {
    @android.webkit.JavascriptInterface <methods>;
}
