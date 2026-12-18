# StockDesk ProGuard 规则
#
# 注意：app/build.gradle.kts 里 release 的 isMinifyEnabled = false，
# WebView 壳不做混淆（避免 @JavascriptInterface 方法与 BuildConfig 字段被裁）。
# 下面的规则保留给将来开启混淆的情况，属于防御性配置，不是占位。

# ---- Kotlin 基础 ----
-keepattributes Signature, InnerClasses, EnclosingMethod, *Annotation*, SourceFile, LineNumberTable
-dontwarn kotlin.**
-dontwarn kotlinx.**

# ---- WebView JS 桥：反射调用，必须全保留 ----
-keepclassmembers class com.wb.stockdesk.WebBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.wb.stockdesk.WebBridge { *; }

# ---- Activity / AppCompat ----
-keep class com.wb.stockdesk.MainActivity { *; }
-keepclassmembers class * extends androidx.appcompat.app.AppCompatActivity { *; }

# ---- BuildConfig：__APP_VERSION__ 注入依赖 VERSION_NAME ----
-keep class com.wb.stockdesk.BuildConfig { *; }

# ---- JNI ----
-keepclasseswithmembernames class * {
    native <methods>;
}

# ---- 枚举 / 序列化 ----
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# ---- AndroidX / Material 常规豁免 ----
-dontwarn androidx.**
-dontwarn com.google.android.material.**
-keep class androidx.webkit.** { *; }

# ---- 保留行号，方便线上崩溃定位 ----
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile