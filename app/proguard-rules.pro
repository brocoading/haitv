# Keep WebView JavaScript bridge methods in R8 release builds
-keepclassmembers class com.example.media.HaiTvMediaBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface
