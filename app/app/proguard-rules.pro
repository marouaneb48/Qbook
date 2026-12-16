# JavaScript calls these by name. Keep the confined bridge in optimized builds.
-keepclassmembers class com.qbook.reader.ReaderBridge {
    @android.webkit.JavascriptInterface <methods>;
}
